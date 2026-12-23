package app.sbridge.android

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Raise quiet modem speech after echo cancellation without buffering another frame. */
internal class HanoferDownlink {
    private var gain = 1f

    fun process(frame: ByteArray, echoMatched: Boolean) {
        val samples = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val count = samples.limit()
        var peak = 0
        var power = 0L
        for (i in 0 until count) {
            val value = samples[i].toInt()
            peak = maxOf(peak, abs(value))
            power += value * value
        }
        if (echoMatched || power <= 64L * 64 * count) {
            gain = 1f
            return
        }
        // Reduce immediately for strong peaks, recover over 100 ms. Never attenuate the original.
        val ceiling = (30000f / peak).coerceIn(1f, 2f)
        gain = minOf(gain, ceiling)
        val step = 10f / AudioBridge.SAMPLE_RATE
        for (i in 0 until count) {
            gain = minOf(ceiling, gain + step)
            samples.put(i, (samples[i] * gain).toInt().toShort())
        }
    }
}
