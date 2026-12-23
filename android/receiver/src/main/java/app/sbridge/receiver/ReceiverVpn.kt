package app.sbridge.receiver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Base64
import app.sbridge.android.LanAudio
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

internal enum class TunnelState {
    OFF, STARTING, ONLINE, BLOCKED;

    fun canRepair(linked: Boolean, allowed: Boolean, callBusy: Boolean) =
        this == BLOCKED && linked && allowed && !callBusy
}

internal class ReceiverVpn : VpnService() {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var transport: Socket? = null
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var upload: ((ByteArray, Int) -> Unit)? = null
    private var writer: FileOutputStream? = null
    @Volatile private var underlying: Network? = null
    @Volatile private var interfaceFailed = false
    private val wifiChanges = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (running && !interfaceFailed) ReceiverService.current?.retryBlockedVpn()
        }

        override fun onLost(network: Network) {
            if (running && underlying == network) runCatching { transport?.close() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || intent == null) {
            cancel()
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        running = true
        active = this
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        runCatching { getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, wifiChanges, handler) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.vpn_title), NotificationManager.IMPORTANCE_LOW))
        connect(checkNotNull(intent.getStringExtra(OFFER)))
        return START_NOT_STICKY
    }

    private fun connect(offer: String) {
        update(TunnelState.STARTING, R.string.vpn_starting)
        thread(name = "SBridge VPN") {
            try {
                tunnel(JSONObject(offer))
            } catch (_: Exception) {
                // A failed session cannot reconnect using an old offer or a different network.
            } finally {
                upload = null
                runCatching { transport?.close() }
                handler.post {
                    if (running) {
                        if (tun != null) update(TunnelState.BLOCKED, R.string.vpn_blocked)
                        else { ReceiverState.vpnError = true; stopSelf() }
                    }
                }
            }
        }
    }

    private fun update(state: TunnelState, text: Int) {
        ReceiverState.tunnel = state
        val stop = PendingIntent.getService(this, 0, Intent(this, ReceiverVpn::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        startForeground(224, Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sbridge_notification).setContentTitle(getString(R.string.vpn_title))
            .setContentText(getString(text)).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, ReceiverActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, getString(R.string.vpn_stop), stop).build()).build())
        ReceiverState.changed()
        ReceiverService.current?.tunnelChanged(state)
    }

    private fun tunnel(msg: JSONObject) {
        val host = checkNotNull(LanAudio.parseAddress(msg.getString("host")))
        val port = msg.getInt("port")
        require(port in 1..65535)
        val wifi = checkNotNull(wifi(this, host)?.first)
        val token = Base64.decode(msg.getString("token"), Base64.NO_WRAP)
        require(token.size == 32)
        // The authenticated pairing supplies the only trust anchor for this one session.
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(
            Base64.decode(msg.getString("cert"), Base64.NO_WRAP).inputStream())
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("paired", cert)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val tls = SSLContext.getInstance("TLSv1.3").apply { init(null, trust.trustManagers, null) }
        val socket = Socket()
        underlying = wifi
        transport = socket
        wifi.bindSocket(socket)
        check(running && protect(socket))
        socket.connect(InetSocketAddress(host, port), 8000)
        socket.tcpNoDelay = true
        socket.soTimeout = 12_000
        val secure = tls.socketFactory.createSocket(socket, host.hostAddress, port, true) as SSLSocket
        secure.enabledProtocols = arrayOf("TLSv1.3")
        secure.startHandshake()
        check(secure.session.peerCertificates.first() == cert)
        val input = DataInputStream(secure.inputStream)
        val output = DataOutputStream(secure.outputStream.buffered())
        output.write(token)
        output.flush()
        token.fill(0)
        check(input.readUnsignedByte() == 1 && running)
        secure.soTimeout = 40_000
        val ipv6 = msg.optBoolean("ipv6")
        if (tun == null) establish(wifi, ipv6)
        else check(setUnderlyingNetworks(arrayOf(wifi)))
        val sink = checkNotNull(writer)
        check(running && !interfaceFailed)
        fun send(data: ByteArray, size: Int) = synchronized(output) {
            output.writeShort(size)
            output.write(data, 0, size)
            output.flush()
        }
        upload = { bytes, n ->
            try {
                if (ipv6 || bytes[0].toInt() ushr 4 == 4) send(bytes, n)
            } catch (_: Exception) { runCatching { socket.close() } }
        }
        handler.post { if (running && !interfaceFailed) update(TunnelState.ONLINE, R.string.vpn_connected) }
        val keepalive = thread(name = "VPN keepalive") {
            try {
                while (running && !socket.isClosed) {
                    Thread.sleep(12_000)
                    send(byteArrayOf(), 0)
                }
            } catch (_: Exception) { runCatching { socket.close() } }
        }
        try {
            val packet = ByteArray(MTU)
            while (running) {
                val n = input.readUnsignedShort()
                if (n == 0) continue
                require(n in 20..MTU)
                input.readFully(packet, 0, n)
                sink.write(packet, 0, n)
            }
        } finally { keepalive.interrupt() }
    }

    private fun establish(wifi: Network, ipv6: Boolean) {
        val builder = Builder().setSession(getString(R.string.vpn_title)).setMtu(MTU).setBlocking(true)
            .addAddress("10.82.0.2", 32).addDnsServer("10.82.0.1").addRoute("0.0.0.0", 0)
            .setUnderlyingNetworks(arrayOf(wifi))
            // Keep the pairing, local audio and the gateway transport outside their own tunnel.
            .addDisallowedApplication(packageName)
        if (ipv6) builder.addAddress("fd42:455a::2", 128).addRoute("::", 0)
        // Without IPv6 addresses/routes VpnService blocks that family by default.
        val descriptor = checkNotNull(builder.establish())
        synchronized(this) {
            if (!running) { descriptor.close(); return }
            tun = descriptor
            writer = FileOutputStream(descriptor.fileDescriptor)
        }
        // One reader for the lifetime of the interface. Drop packets while blocked.
        val reader = FileInputStream(descriptor.fileDescriptor)
        thread(name = "VPN upload") {
            val packet = ByteArray(MTU)
            try {
                while (running) {
                    val n = reader.read(packet)
                    if (n <= 0) break
                    upload?.invoke(packet, n)
                }
            } catch (_: Exception) { /* closed */ }
            finally {
                if (running) handler.post {
                    if (running) {
                        // Keep the installed routes if the interface stops delivering packets.
                        // A broken TUN reader requires an explicit restart by the user.
                        upload = null
                        runCatching { transport?.close() }
                        interfaceFailed = true
                        update(TunnelState.BLOCKED, R.string.vpn_blocked)
                    }
                }
            }
        }
    }

    private fun cancel() {
        if (active === this) active = null
        running = false
        ReceiverService.current?.tunnelChanged(TunnelState.OFF)
    }

    override fun onDestroy() {
        cancel()
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifiChanges) }
        synchronized(this) {
            running = false
            runCatching { tun?.close() }
            tun = null
        }
        runCatching { transport?.close() }
        ReceiverState.tunnel = TunnelState.OFF
        ReceiverState.changed()
        super.onDestroy()
    }

    companion object {
        private var active: ReceiverVpn? = null

        fun repairable() = active?.let { it.running && !it.interfaceFailed && it.tun != null } == true

        fun reconnect(offer: JSONObject): Boolean {
            val service = active ?: return false
            if (!repairable() || ReceiverState.tunnel != TunnelState.BLOCKED) return false
            service.connect(offer.toString())
            return true
        }

        private const val CHANNEL = "receiver_vpn"
        private const val STOP = "app.sbridge.receiver.STOP_VPN"
        private const val OFFER = "offer"
        private const val MTU = 1280

        @Suppress("DEPRECATION")
        fun wifi(context: Context, target: Inet4Address? = null): Pair<Network, Inet4Address>? {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            for (network in manager.allNetworks) {
                val caps = manager.getNetworkCapabilities(network) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                val props = manager.getLinkProperties(network) ?: continue
                if (target != null && props.routes.none { !it.isDefaultRoute && !it.hasGateway() && it.matches(target) }) continue
                val ip = props.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
                    .firstOrNull { it.isSiteLocalAddress && it != target } ?: continue
                return network to ip
            }
            return null
        }

        fun start(context: Context, offer: JSONObject) {
            context.startForegroundService(Intent(context, ReceiverVpn::class.java).putExtra(OFFER, offer.toString()))
        }

        fun stop(context: Context) {
            active?.cancel()
            context.stopService(Intent(context, ReceiverVpn::class.java))
        }
    }
}
