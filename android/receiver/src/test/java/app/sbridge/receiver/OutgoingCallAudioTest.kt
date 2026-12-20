package app.sbridge.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingCallAudioTest {
    @Test
    fun occasionalBluetoothPacketsDoNotReplaceRecentWifiAudio() {
        assertTrue(ReceiverCallTransport.WIFI.canReplaceWifi(0))
        assertTrue(ReceiverCallTransport.BLUETOOTH.canReplaceWifi(null))
        assertFalse(ReceiverCallTransport.BLUETOOTH.canReplaceWifi(349))
        assertTrue(ReceiverCallTransport.BLUETOOTH.canReplaceWifi(350))
    }

    @Test
    fun onlyTwoWayAudioRequiresReceiverMicrophone() {
        for (mode in listOf("none", "listen", "unknown")) {
            assertNull(ReceiverService.requiredCallAudio(mode, micAllowed = true))
            assertNull(ReceiverService.requiredCallAudio(mode, micAllowed = false))
        }
        assertEquals(R.string.r_dial_microphone_needed, ReceiverService.requiredCallAudio("two_way", micAllowed = false))
        assertNull(ReceiverService.requiredCallAudio("two_way", micAllowed = true))
    }
}
