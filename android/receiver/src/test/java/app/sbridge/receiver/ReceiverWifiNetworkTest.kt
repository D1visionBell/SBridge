package app.sbridge.receiver

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverWifiNetworkTest {
    @Test fun distinguishesSavedNetworksFromNewPasswordProtectedNetworks() {
        val saved = ReceiverWifiNetwork.read(JSONObject("""{"ssid":"Home","security":"saved","network_id":4}"""))
        val wpa2 = ReceiverWifiNetwork.read(JSONObject("""{"ssid":"Guest","security":"wpa2"}"""))
        val open = ReceiverWifiNetwork.read(JSONObject("""{"ssid":"Open","security":"open"}"""))
        assertFalse(checkNotNull(saved).needsPassword)
        assertTrue(checkNotNull(wpa2).needsPassword)
        assertFalse(checkNotNull(open).needsPassword)
        assertNull(ReceiverWifiNetwork.read(JSONObject("""{"ssid":"Invalid","security":"saved","network_id":-2}""")))
    }
}
