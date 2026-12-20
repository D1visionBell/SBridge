package app.sbridge.android

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class TelephonyPcmTest {
    private fun tone(hz: Int, bytes: Int): ByteArray {
        val frame = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(bytes / 2) { frame.putShort((12_000 * sin(2 * PI * hz * it / AudioBridge.SAMPLE_RATE)).toInt().toShort()) }
        return frame.array()
    }

    @Test fun preservesDurationAndSpeechBandOnBothFrameSizes() {
        for (size in listOf(AudioBridge.FRAME_BYTES, LanPcm.FRAME_BYTES)) {
            assertNull(TelephonyPcm.converter(48_000, true, size))
            for (rate in listOf(8_000, 16_000)) {
                val down = TelephonyPcm(rate, false, size)
                val up = TelephonyPcm(rate, true, size)
                val speech = tone(1000, size)
                repeat(5) {
                    val narrow = down.convert(speech)
                    assertEquals(size * rate / 48_000, narrow.size)
                    val output = up.convert(narrow)
                    assertEquals(size, output.size)
                    assertTrue(UplinkCheck.rms(output).toDouble() in 7000.0..9000.0)
                }
                down.reset()
                up.reset()
                assertArrayEquals(ByteArray(size), up.convert(down.convert(ByteArray(size))))
                val now = 5_000_000_000L
                assertEquals(now - 100_000_000, PcmCaptureClock.frameEndNanos(0, rate / 10L, now, now, rate))
            }
        }
    }

    @Test fun suppressesFoldingAndCarriesFilterHistoryAcrossFrames() {
        for (rate in listOf(8_000, 16_000)) {
            val size = AudioBridge.FRAME_BYTES
            val down = TelephonyPcm(rate, false, size)
            val high = tone(11_000, size)
            down.convert(high)
            assertTrue(UplinkCheck.rms(down.convert(high)) < 50)
            val half = TelephonyPcm(rate, false, size / 2)
            val input = tone(1350, size)
            down.reset()
            val joined = half.convert(input.copyOfRange(0, size / 2)).copyOf() +
                half.convert(input.copyOfRange(size / 2, size))
            assertArrayEquals(down.convert(input), joined)
        }
    }

    @Test fun onlyStalledPreviouslyAdvancingPlaybackTriggersRecovery() {
        val progress = PlaybackProgress()
        assertFalse(progress.stalled(0, 0))
        assertFalse(progress.stalled(0, 8_000))
        assertFalse(progress.stalled(120, 9_000))
        assertFalse(progress.stalled(120, 10_999))
        assertTrue(progress.stalled(120, 11_000))
        assertFalse(progress.stalled(240, 11_500))
        assertFalse(progress.stalled(null, 14_000))
        assertFalse(progress.stalled(240, 17_000))
    }
}
