package app.sbridge.android

import org.junit.Assert.*
import org.junit.Test

class HotspotVpnTest {
    @Test fun requiresSupportedModem() {
        assertTrue(HotspotVpn.modem("SCR01", 30))
        assertFalse(HotspotVpn.modem("SM-A175F", 37))
        assertFalse(HotspotVpn.modem("SM-G991B", 30))
        assertFalse(HotspotVpn.modem("SCR01", 31))
        assertFalse(HotspotVpn.modem("SCR01 clone", 30))
    }

    @Test fun onlyReadyCanStart() {
        assertTrue(HotspotVpn.State("ready").canChange)
        for (phase in listOf("root","checking","missing","profile","hotspot","conflict",
            "routing","unsupported","update","unverified","interrupted","unavailable","unknown")) {
            assertFalse(phase, HotspotVpn.State(phase).canChange)
        }
    }

    @Test fun userMayStopWhileRecoveringOrWhenTheHotspotIsOff() {
        for (phase in listOf("routing","root","retry","hotspot","failed","cleanup","interrupted"))
            assertTrue(phase, HotspotVpn.State(phase, true).canChange)
        assertFalse(HotspotVpn.State("stopping", true).canChange)
    }
}
