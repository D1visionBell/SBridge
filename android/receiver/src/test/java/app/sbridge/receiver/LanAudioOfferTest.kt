package app.sbridge.receiver

import app.sbridge.android.LanAudioOffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAudioOfferTest {
    @Test fun changingSenderIpWithdrawsTheOldRouteAndRejectsLateOffers() {
        val before = offer("192.168.1.10", 1)
        val oldPeer = before.targets.single()
        assertTrue(before.allows(oldPeer))

        val withdrawn = before.replacingTargets(emptyList())
        val packet = withdrawn.write(JSONObject())
        assertFalse(packet.has("lan_port"))
        val outage = requireNotNull(LanAudioOffer.read(packet))
        assertTrue(before.acceptsRefresh(outage))
        assertFalse(outage.allows(oldPeer)) // No endpoint can carry UDP during the outage.

        val after = offer("192.168.1.20", revision = 3, port = 9001)
        assertEquals(after, outage.replacingTargets(after.targets))
        assertEquals(after, LanAudioOffer.read(after.write(JSONObject())))
        assertTrue(outage.acceptsRefresh(after))
        assertFalse(after.allows(oldPeer))
        assertTrue(after.allows(after.targets.single()))
        assertFalse(after.acceptsRefresh(before))
        assertFalse(after.acceptsRefresh(outage))
        assertFalse(after.acceptsRefresh(after))
        assertEquals(after, after.replacingTargets(after.targets))
    }

    @Test fun legacyOffersStillWorkWithoutOptingIntoRefreshes() {
        val legacy = offer("192.168.1.10")
        assertFalse(legacy.write(JSONObject()).has("lan_revision"))
        assertTrue(legacy.allows(legacy.targets.single()))
        assertFalse(legacy.acceptsRefresh(offer("192.168.1.20", 1)))
        assertNull(LanAudioOffer.read(JSONObject().put("lan_hosts", JSONArray())))
        assertNull(LanAudioOffer.read(JSONObject().put("lan_revision", 0).put("lan_hosts", JSONArray())))
    }

    private fun offer(host: String, revision: Int? = null, port: Int = 9000): LanAudioOffer = requireNotNull(LanAudioOffer.read(
        JSONObject().put("lan_port", port).put("lan_hosts", JSONArray(listOf(host))).apply {
            if (revision != null) put("lan_revision", revision)
        }
    ))
}
