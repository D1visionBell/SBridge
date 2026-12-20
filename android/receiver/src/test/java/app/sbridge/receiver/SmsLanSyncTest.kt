package app.sbridge.receiver

import app.sbridge.android.LanAudio
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsLanSyncTest {
    @Test fun requiresAllOrderedFramesAndBleCompletionBeforeCommit() {
        val end = JSONObject().put("type", "sync_end").put("smsCursor", "100:1")
        val incomplete = SmsLanPage(2)
        incomplete.completion(end)
        incomplete.frame("sync_begin")
        assertThrows(IllegalArgumentException::class.java) { incomplete.completeStream() }
        assertNull(incomplete.committable)
        assertThrows(IllegalArgumentException::class.java) { incomplete.frame("sync_end") }

        incomplete.frame("sms_batch")
        assertNull(incomplete.committable)
        incomplete.completeStream()
        assertSame(end, incomplete.committable)
        assertThrows(IllegalArgumentException::class.java) { incomplete.frame("sms_batch") }
        assertThrows(IllegalArgumentException::class.java) { incomplete.completion(end) }

        val endLast = SmsLanPage(1)
        assertThrows(IllegalArgumentException::class.java) { endLast.frame("sms_batch") }
        endLast.frame("sync_begin")
        endLast.completeStream()
        assertNull(endLast.committable)
        endLast.completion(end)
        assertSame(end, endLast.committable)
    }

    @Test fun onlyDirectUnicastWifiAddressesAreEligible() {
        val local = requireNotNull(LanAudio.parseAddress("192.168.10.2"))
        fun onLink(host: String) = smsLanOnLink(local, 24, requireNotNull(LanAudio.parseAddress(host)))
        assertTrue(onLink("192.168.10.3"))
        assertFalse(onLink("192.168.10.2"))
        assertFalse(onLink("192.168.10.0"))
        assertFalse(onLink("192.168.10.255"))
        assertFalse(onLink("192.168.11.3"))
        assertNull(LanAudio.parseAddress("127.0.0.1"))
        assertNull(LanAudio.parseAddress("example.org"))
    }
}
