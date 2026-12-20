package app.sbridge.receiver

import app.sbridge.android.CallMedia
import app.sbridge.android.SbridgeOpus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownlinkCodecTest {
    @Test fun libOpusRequiresAnExplicitSingleFrameL2capOffer() {
        assertTrue(SbridgeOpus.acceptsDownlink(CallMedia.COC, offered = true, paired = false))
        assertFalse(SbridgeOpus.acceptsDownlink(CallMedia.COC, offered = false, paired = false))
        assertFalse(SbridgeOpus.acceptsDownlink(CallMedia.COC, offered = true, paired = true))
        for (media in listOf(CallMedia.GATT, CallMedia.WIFI, null)) {
            assertFalse(SbridgeOpus.acceptsDownlink(media, offered = true, paired = false))
        }
    }
}
