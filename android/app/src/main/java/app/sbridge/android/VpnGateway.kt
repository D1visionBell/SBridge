package app.sbridge.android

import android.net.LinkProperties
import android.net.Network
import android.net.RouteInfo
import android.os.Build
import com.sun.jna.Library
import com.sun.jna.Native
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address

private fun RouteInfo.unicast() = Build.VERSION.SDK_INT < 33 || type == RouteInfo.RTN_UNICAST

// Some VPNs advertise the Internet as many prefixes to keep LAN traffic local.
// Only skip ranges that the packet gateway already refuses as destinations.
internal fun coversPublicIpv4(prefixes: List<Pair<Inet4Address, Int>>): Boolean {
    val ranges = mutableListOf(0x0a000000L..0x0affffffL, 0xac100000L..0xac1fffffL,
        0xc0a80000L..0xc0a8ffffL, 0x7f000000L..0x7fffffffL, 0xa9fe0000L..0xa9feffffL)
    for ((ip, prefix) in prefixes) {
        if (prefix !in 0..32) return false
        val address = ip.address.fold(0L) { v, b -> (v shl 8) or (b.toLong() and 255) }
        val size = 1L shl (32 - prefix)
        val first = address and (size - 1).inv()
        ranges.add(first until first + size)
    }
    var next = 0x01000000L // 0/8 is non-public.
    for (range in ranges.sortedBy { it.first }) {
        if (range.first > next) return false
        next = maxOf(next, range.last + 1)
        if (next >= 0xe0000000L) return true // Multicast and reserved space follow.
    }
    return false
}

internal fun LinkProperties.supportsVpnSharing(): Boolean = VpnRoutes.read(this) != null

internal interface VpnGatewayLib : Library {
    fun OpenGateway(handle: Long, local: String, peer: String, dns: String, blocked: String,
                    ipv6: Int, result: ByteArray, length: Int): Int
    fun GatewayAlive(id: Int): Int
    fun GatewayConnected(id: Int): Int
    fun CloseGateway(id: Int)
}

internal class VpnGateway private constructor(private val id: Int, val local: Inet4Address,
                                               val offer: JSONObject, private val routes: VpnRoutes) {
    fun active(properties: LinkProperties?) = properties != null &&
        routes == VpnRoutes.read(properties) && lib.GatewayAlive(id) == 1

    fun close() { lib.CloseGateway(id) }
    fun connected() = lib.GatewayConnected(id) == 1

    companion object {
        private val lib by lazy { Native.load("sbridgevpn", VpnGatewayLib::class.java) }

        fun open(network: Network, properties: LinkProperties, host: Inet4Address, peer: Inet4Address): VpnGateway {
            val routes = checkNotNull(VpnRoutes.read(properties))
            val bytes = ByteArray(4096)
            val id = lib.OpenGateway(network.networkHandle, checkNotNull(host.hostAddress), checkNotNull(peer.hostAddress),
                routes.dns, routes.blocked, if (routes.ipv6) 1 else 0, bytes, bytes.size)
            check(id != 0)
            try {
                val json = JSONObject(bytes.decodeToString(0, bytes.indexOf(0))).put("host", host.hostAddress)
                    .put("ipv6", routes.ipv6)
                return VpnGateway(id, host, json, routes)
            } catch (e: Exception) {
                lib.CloseGateway(id)
                throw e
            } finally { bytes.fill(0) }
        }
    }
}

private data class VpnRoutes(val dns: String, val blocked: String, val ipv6: Boolean) {
    companion object {
        fun read(props: LinkProperties): VpnRoutes? {
            val unicast = props.routes.filter { it.unicast() }
            if (!coversPublicIpv4(unicast.mapNotNull { route ->
                    (route.destination.address as? Inet4Address)?.let { it to route.destination.prefixLength }
                })) return null
            val v6 = unicast.any { it.isDefaultRoute && it.destination.address is Inet6Address }
            val blocked = if (Build.VERSION.SDK_INT >= 33) props.routes.filter { it.type != RouteInfo.RTN_UNICAST }
                .map { it.destination.toString() }.sorted().joinToString(" ") else ""
            // The DNS target is the only private address the gateway may use.
            val candidates = props.dnsServers.filter { it is Inet4Address || v6 }
                .ifEmpty { listOf(java.net.InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))) }
            val dns = candidates.firstOrNull { ip ->
                unicast.any { it.matches(ip) } && props.routes.none { !it.unicast() && it.matches(ip) }
            } ?: return null
            return VpnRoutes(dns.hostAddress ?: return null, blocked, v6)
        }
    }
}
