package app.sbridge.android

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.Closeable
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// A short-lived Wi-Fi proxy for one address announced over the authenticated relay.
internal class VpnShare(
    private val manager: ConnectivityManager,
    private val network: Network,
    val local: Inet4Address,
    private val peer: Inet4Address,
    private val deadline: Long,
    private val ended: () -> Unit
) : Closeable {
    private val server = ServerSocket()
    private val closed = AtomicBoolean()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val slots = Semaphore(24)
    val port get() = server.localPort

    fun start() {
        check(available())
        server.bind(InetSocketAddress(local, 0), 16)
        thread(name = "VPN share") {
            try {
                while (!closed.get()) {
                    val client = server.accept()
                    if (client.inetAddress != peer || !slots.tryAcquire()) {
                        client.close()
                        continue
                    }
                    sockets.add(client)
                    thread(name = "VPN request") {
                        try {
                            client.use { if (!closed.get()) tunnel(it) }
                        } catch (_: Exception) {
                            // A failed VPN connection must never retry on the default network.
                        } finally {
                            sockets.remove(client)
                            slots.release()
                        }
                    }
                }
            } catch (_: Exception) {
                // Closing the listener interrupts accept.
            } finally { close() }
        }
    }

    private fun available(): Boolean = android.os.SystemClock.elapsedRealtime() < deadline &&
        manager.activeNetwork == network &&
        manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true &&
        manager.getLinkProperties(network)?.supportsVpnSharing() == true

    private fun tunnel(client: Socket) {
        client.soTimeout = 8_000
        val input = client.getInputStream().buffered()
        val host = connectHost(input)
        val output = client.getOutputStream()
        if (host == null || !available()) {
            output.write("HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val destination = network.getAllByName(host).firstOrNull(::publicDestination) ?: return
        val route = manager.getLinkProperties(network)?.routes?.filter { it.matches(destination) }
            ?.maxByOrNull { it.destination.prefixLength } ?: return
        if (android.os.Build.VERSION.SDK_INT >= 33 && route.type != android.net.RouteInfo.RTN_UNICAST) return
        Socket().use { remote ->
            sockets.add(remote)
            try {
                if (closed.get() || !available()) return
                network.bindSocket(remote)
                remote.connect(InetSocketAddress(destination, 443), 10_000)
                if (closed.get() || !available()) return
                client.soTimeout = 120_000
                remote.soTimeout = 120_000
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                thread(name = "VPN upload") {
                    try {
                        input.copyTo(remote.getOutputStream())
                        remote.shutdownOutput()
                    } catch (_: Exception) { runCatching { remote.close() } }
                }
                remote.getInputStream().copyTo(output)
            } finally { sockets.remove(remote) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
        ended()
    }

    companion object {
        fun localFor(addresses: List<Inet4Address>, peer: Inet4Address): Inet4Address? =
            addresses.firstOrNull { local ->
                val prefix = NetworkInterface.getByInetAddress(local)?.interfaceAddresses
                    ?.firstOrNull { it.address == local }?.networkPrefixLength?.toInt()
                prefix != null && prefix in 8..30 && peer !in addresses &&
                    sameSubnet(local, peer, prefix)
            }
    }
}

internal fun sameSubnet(local: Inet4Address, peer: Inet4Address, prefix: Int): Boolean {
    val left = local.address
    val right = peer.address
    if (prefix !in 8..30 || local == peer || !local.isSiteLocalAddress || !peer.isSiteLocalAddress) return false
    // Neither the subnet itself nor its broadcast address can be the paired device.
    val hostMask = -1 ushr prefix
    val host = java.nio.ByteBuffer.wrap(right).int and hostMask
    return host != 0 && host != hostMask && (0 until prefix).all { bit ->
        val mask = 128 shr (bit % 8)
        (left[bit / 8].toInt() xor right[bit / 8].toInt()) and mask == 0
    }
}

internal fun publicDestination(address: InetAddress): Boolean {
    if (address !is Inet4Address || address.isSiteLocalAddress || address.isLoopbackAddress ||
        address.isLinkLocalAddress || address.isMulticastAddress) return false
    val a = address.address[0].toInt() and 255
    val b = address.address[1].toInt() and 255
    return a in 1..223 && !(a == 100 && b in 64..127) && !(a == 198 && b in 18..19) &&
        !(a == 192 && b == 0)
}

private val hostLabel = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")

internal fun connectHost(input: InputStream): String? {
    val header = StringBuilder()
    while (header.length < 8192) {
        val c = input.read()
        if (c !in 32..126 && c != 13 && c != 10 && c != 9) return null
        header.append(c.toChar())
        if (!header.endsWith("\r\n\r\n")) continue
        val line = header.toString().substringBefore("\r\n").split(' ')
        if (line.size != 3 || line[0] != "CONNECT" || line[2] !in listOf("HTTP/1.0", "HTTP/1.1") ||
            !line[1].endsWith(":443")) return null
        val host = line[1].removeSuffix(":443")
        return host.takeIf { it.length <= 253 && '.' in it && !it.endsWith(".local", true) &&
            it.split('.').all(hostLabel::matches) }
    }
    return null
}
