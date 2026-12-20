package app.sbridge.android

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class GuidedVoiceTest {
    private class Decoder : Opus.CallDecoder {
        var released = false
        override fun decode(packet: ByteArray, outputWaitUs: Long) =
            ByteArray(AudioBridge.FRAME_BYTES) { packet.single() }
        override fun release() { released = true }
    }

    @Test fun trimCodecDelayAndPreserveLastSamples() {
        val decoder = Decoder()
        val clip = byteArrayOf(0, 1, 0, 2, 0, 1, 7, 0, 1, 9)
        val pcm = GuidedVoice.decode(ByteArrayInputStream(clip), decoder)
        assertEquals(AudioBridge.FRAME_BYTES, pcm.size)
        assertTrue(pcm.dropLast(4).all { it == 7.toByte() })
        assertTrue(pcm.takeLast(4).all { it == 9.toByte() })
        assertTrue(decoder.released)
    }

    @Test fun rejectInvalidLengthsAndAlwaysRelease() {
        for (invalid in listOf(byteArrayOf(0, 0, 0, 1), byteArrayOf(0, 1, 0, 1, 0, 1),
            byteArrayOf(0, 1, 0, 1, 127, 127))) {
            val decoder = Decoder()
            assertTrue(runCatching { GuidedVoice.decode(ByteArrayInputStream(invalid), decoder) }.isFailure)
            assertTrue(decoder.released)
        }
    }
}
