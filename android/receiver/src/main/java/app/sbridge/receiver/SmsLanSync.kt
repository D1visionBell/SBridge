package app.sbridge.receiver

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.util.Base64
import app.sbridge.android.LanAudio
import app.sbridge.android.Wire
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal class SmsLanPage(frames: Int) {
    private var remaining = frames.also { require(it in 1..6_000) }
    private var started = false
    private var streamComplete = false
    private var end: JSONObject? = null
    val committable: JSONObject? get() = end.takeIf { streamComplete }

    fun frame(type: String) {
        require(remaining > 0)
        if (!started) require(type == "sync_begin")
        else require(type in BATCH_TYPES)
        started = true
        remaining--
    }

    fun completeStream() {
        require(remaining == 0)
        streamComplete = true
    }

    fun completion(packet: JSONObject) {
        require(end == null)
        end = packet
    }

    private companion object {
        val BATCH_TYPES = setOf("sms_batch", "sms_unread_batch", "sms_deleted_batch", "contacts_batch", "calls_batch")
    }
}

internal class SmsLanSync private constructor(
    private val request: String,
    private val key: ByteArray,
    private val frames: Int,
    private val endpoints: List<InetSocketAddress>,
) : Closeable {
    val page = SmsLanPage(frames)
    @Volatile private var closed = false
    private var socket: Socket? = null

    fun start(context: Context, handler: Handler, onFrame: (JSONObject) -> Unit, onDone: (Boolean) -> Unit) {
        thread(name = "sbridge-receiver-sms-lan", isDaemon = true) {
            val ok = runCatching {
                val tcp = open(context) ?: error("No on-link Wi-Fi endpoint")
                tcp.use {
                    val session = Wire.smsLanSession(key, central = true)
                    tcp.getOutputStream().write(Wire.frame(session.seal(byteArrayOf())))
                    val input = DataInputStream(tcp.getInputStream().buffered())
                    var total = 0
                    repeat(frames) {
                        val size = input.readInt()
                        require(size in 25..Wire.MAX_FRAME)
                        total += size
                        require(total <= 72 * 1_024 * 1_024)
                        val bytes = ByteArray(size).also(input::readFully)
                        val frame = JSONObject(Wire.decode(session.open(bytes)))
                        require(frame.opt("id") == request)
                        // Keep at most one decoded frame queued on the service thread.
                        val applied = CountDownLatch(1)
                        check(handler.post {
                            try { if (!closed) onFrame(frame) } finally { applied.countDown() }
                        })
                        check(applied.await(5, TimeUnit.SECONDS) && !closed)
                    }
                    require(input.read() == -1)
                }
            }.isSuccess
            if (!closed) handler.post { if (!closed) onDone(ok) }
        }
    }

    private fun open(context: Context): Socket? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        for (network in manager.smsWifiNetworks()) {
            val local = manager.getLinkProperties(network)?.linkAddresses.orEmpty()
            for (endpoint in endpoints) {
                if (closed) return null
                val remote = endpoint.address as Inet4Address
                if (local.none { address ->
                    val ip = address.address as? Inet4Address
                    ip != null && smsLanOnLink(ip, address.prefixLength, remote)
                }) continue
                val candidate = runCatching { network.socketFactory.createSocket() }.getOrNull() ?: continue
                if (!track(candidate)) {
                    candidate.close()
                    return null
                }
                if (runCatching {
                    candidate.soTimeout = 5_000
                    candidate.connect(endpoint, 1_500)
                }.isSuccess) return candidate
                runCatching { candidate.close() }
            }
        }
        return null
    }

    @Synchronized
    private fun track(candidate: Socket): Boolean {
        if (closed) return false
        socket = candidate
        return true
    }

    @Synchronized
    override fun close() {
        closed = true
        runCatching { socket?.close() }
        socket = null
    }

    companion object {
        const val CAPABILITY = "sms_lan_v1"

        fun hasWifi(context: Context): Boolean = runCatching {
            context.getSystemService(ConnectivityManager::class.java).smsWifiNetworks().isNotEmpty()
        }.getOrDefault(false)

        fun offer(request: String, packet: JSONObject): SmsLanSync {
            val encoded = packet.get("key") as String
            require(encoded.length == 44)
            val key = Base64.decode(encoded, Base64.NO_WRAP)
            require(key.size == 32)
            val frames = packet.get("frames") as Int
            val offered = packet.getJSONArray("endpoints")
            require(offered.length() in 1..4)
            val endpoints = (0 until offered.length()).map { index ->
                val endpoint = offered.getJSONObject(index)
                val host = requireNotNull(LanAudio.parseAddress(endpoint.get("host") as String))
                val port = endpoint.get("port") as Int
                require(port in 1024..65_535)
                InetSocketAddress(host, port)
            }.distinct()
            return SmsLanSync(request, key, frames, endpoints)
        }
    }
}

private fun ConnectivityManager.smsWifiNetworks(): List<Network> = allNetworks.filter { network ->
    val capabilities = getNetworkCapabilities(network)
    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
}

internal fun smsLanOnLink(local: Inet4Address, prefix: Int, remote: Inet4Address): Boolean {
    if (prefix !in 1..31 || local == remote || !(remote.isSiteLocalAddress || remote.isLinkLocalAddress)) return false
    val hostMask = -1 ushr prefix
    val localIp = ByteBuffer.wrap(local.address).int
    val remoteIp = ByteBuffer.wrap(remote.address).int
    val host = remoteIp and hostMask
    return ((localIp xor remoteIp) and hostMask.inv()) == 0 && (prefix == 31 || host != 0 && host != hostMask)
}
