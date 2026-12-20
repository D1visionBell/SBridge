package app.sbridge.android

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Mono PCM16 conversion only at the SIM boundary. Opus, LAN, tones and echo checks stay at 48 kHz. */
internal class TelephonyPcm(rate: Int, private val upsample: Boolean, wireBytes: Int) {
    private val factor = AudioBridge.SAMPLE_RATE / rate
    private val output = ByteArray(if (upsample) wireBytes else wireBytes / factor)

    // Windowed sinc low-pass before decimation or after zero insertion. Carry the delay line
    // across 10/20 ms blocks, but discard it on a new readiness generation.
    private val taps = run {
        require(rate == 16_000 || rate == 8_000)
        val radius = 10 * factor
        val cutoff = 0.88 / factor
        val kernel = DoubleArray(radius * 2 + 1) { i ->
            val x = i - radius
            if (x == 0) cutoff else sin(PI * cutoff * x) / (PI * x) * (0.5 + 0.5 * cos(PI * x / radius))
        }
        val scale = (if (upsample) factor.toDouble() else 1.0) / kernel.sum()
        FloatArray(kernel.size) { (kernel[it] * scale).toFloat() }
    }
    private val samples = FloatArray(taps.size - 1 + wireBytes / 2)

    fun reset() = samples.fill(0f)

    fun convert(input: ByteArray): ByteArray {
        val history = taps.size - 1
        val stride = if (upsample) factor else 1
        require(input.size * stride == (samples.size - history) * 2)
        for (i in 0 until input.size / 2) {
            val value = (input[i * 2].toInt() and 255) or (input[i * 2 + 1].toInt() shl 8)
            samples[history + i * stride] = value.toFloat()
        }
        // Only visit non-zero phases for interpolation and retained outputs for decimation.
        for (i in 0 until output.size / 2) {
            val start = if (upsample) i else i * factor
            var k = if (upsample) (factor - i % factor) % factor else 0
            var sum = 0f
            while (k < taps.size) {
                sum += samples[start + k] * taps[k]
                k += stride
            }
            val value = sum.roundToInt().coerceIn(-32768, 32767)
            output[i * 2] = value.toByte()
            output[i * 2 + 1] = (value shr 8).toByte()
        }
        samples.copyInto(samples, 0, samples.size - history)
        return output
    }

    companion object {
        val rates = listOf(AudioBridge.SAMPLE_RATE, 16_000, 8_000)
        private val portDefaults = listOf(16_000, AudioBridge.SAMPLE_RATE, 8_000)

        // Device rate lists may be incomplete. Prioritize a declared rate without excluding other formats.
        fun portRates(advertised: IntArray?): List<Int> =
            if (advertised == null || advertised.isEmpty()) portDefaults
            else portDefaults.sortedBy { if (it in advertised) 0 else 1 }

        fun converter(rate: Int, upsample: Boolean, wireBytes: Int) =
            if (rate == AudioBridge.SAMPLE_RATE) null else TelephonyPcm(rate, upsample, wireBytes)
    }
}

/** Only downlink-only telephony PCM can use this adapter. Never combine call directions. */
internal class StereoDownlink(monoBytes: Int) {
    private val mono = ByteArray(monoBytes)

    fun convert(input: ByteArray): ByteArray {
        require(input.size == mono.size * 2 && input.size % 4 == 0)
        var leftPower = 0L
        var rightPower = 0L
        var cross = 0L
        for (i in input.indices step 4) {
            val left = sample(input, i).toLong()
            val right = sample(input, i + 2).toLong()
            leftPower += left * left
            rightPower += right * right
            cross += left * right
        }
        // Some devices pad one channel with zeros or deliver the second with inverted polarity.
        val stronger = maxOf(leftPower, rightPower)
        val single = minOf(leftPower, rightPower) * 16 < stronger || cross * 2 < -stronger
        val offset = if (rightPower > leftPower) 2 else 0
        for (i in input.indices step 4) {
            val value = if (single) sample(input, i + offset) else (sample(input, i) + sample(input, i + 2)) / 2
            mono[i / 2] = value.toByte()
            mono[i / 2 + 1] = (value shr 8).toByte()
        }
        return mono
    }

    private fun sample(input: ByteArray, i: Int) =
        (input[i].toInt() and 255) or (input[i + 1].toInt() shl 8)
}
