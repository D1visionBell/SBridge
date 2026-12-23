package app.sbridge.android

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class VpnShareTest {
    private fun ip(text: String) = InetAddress.getByName(text) as Inet4Address

    @Test fun splitRoutesMayOmitLanButNotPublicDestinations() {
        val routes = ("0.0.0.0/5 8.0.0.0/7 11.0.0.0/8 12.0.0.0/6 16.0.0.0/4 32.0.0.0/3 " +
            "64.0.0.0/2 128.0.0.0/3 160.0.0.0/5 168.0.0.0/6 172.0.0.0/12 172.32.0.0/11 " +
            "172.64.0.0/10 172.128.0.0/9 173.0.0.0/8 174.0.0.0/7 176.0.0.0/4 192.0.0.0/9 " +
            "192.128.0.0/11 192.160.0.0/13 192.169.0.0/16 192.170.0.0/15 192.172.0.0/14 " +
            "192.176.0.0/12 192.192.0.0/10 193.0.0.0/8 194.0.0.0/7 196.0.0.0/6 200.0.0.0/5 " +
            "208.0.0.0/4").split(' ').map { ip(it.substringBefore('/')) to it.substringAfter('/').toInt() }
        assertTrue(coversPublicIpv4(routes.reversed()))
        assertFalse(coversPublicIpv4(routes.filterNot { it.first == ip("192.169.0.0") }))
        assertFalse(coversPublicIpv4(listOf(ip("10.0.0.0") to 8)))
        assertTrue(coversPublicIpv4(listOf(ip("0.0.0.0") to 0)))
        assertTrue(coversPublicIpv4(listOf(ip("128.0.0.0") to 1, ip("0.0.0.0") to 1)))
    }

    @Test fun onlyHttpsConnectAndNoPayloadConsumption() {
        val input = "CONNECT www.example.com:443 HTTP/1.1\r\nHost: www.example.com:443\r\n\r\nTLS".byteInputStream()
        assertEquals("www.example.com", connectHost(input))
        assertEquals("TLS", input.reader().readText())
        for (invalid in listOf("GET / HTTP/1.1", "CONNECT a.local:443 HTTP/1.1",
            "CONNECT a.b:80 HTTP/1.1", "CONNECT user@a.b:443 HTTP/1.1",
            "CONNECT a.b:443 HTTP/1.1\r\nX: " + "x".repeat(8192))) {
            assertNull(connectHost("$invalid\r\n\r\n".byteInputStream()))
        }
        assertNull(connectHost("CONNECT example.com:443 HTTP/1.1\r\n".byteInputStream()))
    }

    @Test fun refuseInternalAndSpecialDestinations() {
        for (address in listOf("127.0.0.1", "0.0.0.0", "10.0.0.1", "192.168.10.1",
            "169.254.169.254", "100.64.0.1", "172.20.4.3", "224.0.0.1", "255.255.255.255", "::1")) {
            assertFalse(publicDestination(InetAddress.getByName(address)))
        }
        assertTrue(publicDestination(ip("1.1.1.1")))
    }

    @Test fun onlyAnotherDeviceOnTheSameSubnet() {
        val local = ip("192.168.44.1")
        assertTrue(sameSubnet(local, ip("192.168.44.126"), 25))
        assertFalse(sameSubnet(local, ip("192.168.44.127"), 25))
        assertFalse(sameSubnet(local, ip("192.168.44.0"), 25))
        assertFalse(sameSubnet(ip("203.0.113.1"), ip("203.0.113.2"), 24))
        assertTrue(sameSubnet(local, ip("192.168.44.2"), 30))
        assertFalse(sameSubnet(local, ip("192.168.44.3"), 30))
        assertFalse(sameSubnet(local, ip("192.168.44.128"), 25))
        assertFalse(sameSubnet(local, local, 24))
        assertFalse(sameSubnet(local, ip("192.168.1.7"), 24))
    }
}
