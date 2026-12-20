package app.sbridge.android

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Two one-way acoustic loops, each with a fresh challenge. No microphone or modem samples
 * are copied to either output. This prevents a feedback loop between the two speakerphones.
 * Each leg is owned by a single PCM worker. The route monitor only reads the verdicts.
 */
internal class AcousticCalibration(val revision: Int, random: Random = Random.Default) {
    val receiver = Leg(2_500, random) // Receiver speaker -> third phone mic -> SIM downlink
    val cellular = Leg(8_500, random) // SIM uplink -> third phone speaker -> Receiver mic
    val verified get() = receiver.matched && cellular.matched

    class Leg(private val startMs: Long, random: Random, private val challenge: Boolean = false,
              listen: Boolean = !challenge) {
        @Volatile var matched = false
            private set
        private val symbols = IntArray(SYMBOLS).also { sequence ->
            for (i in sequence.indices) {
                var value: Int
                do value = if (challenge) 2 * random.nextInt(frequencies.size / 2) else random.nextInt(frequencies.size)
                while (i > 0 && value == sequence[i - 1])
                sequence[i] = value
            }
        }
        fun detector(response: Boolean = false) =
            Detector(if (response) IntArray(symbols.size) { symbols[it] + 1 } else symbols.copyOf(),
                local = challenge && !response)

        private val detector = if (listen) detector() else null
        @Volatile var emitted = false
            private set
        private var sent = 0
        private var burst = -1
        private var completed = false
        private val full = ByteArray(AudioBridge.FRAME_BYTES)
        private val half = ByteArray(AudioBridge.FRAME_BYTES / 2)

        /** Input and output are 10 or 20 ms of mono PCM16 at 48 kHz. A null input is a gap. */
        fun process(input: ByteArray?, elapsedMs: Long): ByteArray {
            val out = if (input?.size == half.size) half else full
            out.fill(0)
            val age = elapsedMs - startMs
            if (matched || age !in 0L until 2 * BURST_MS) return out
            val index = (age / BURST_MS).toInt()
            if (burst != index) {
                burst = index
                sent = 0
                completed = false
                detector?.reset()
            }
            for (offset in out.indices step TICK_BYTES) {
                val recognized = detector?.acceptTick(input, offset) == true
                if (completed && recognized) {
                    matched = true
                    break
                }
                // Do not start a late burst if the worker has been stalled.
                if (sent == 0 && age % BURST_MS > 250) continue
                if (sent < SYMBOLS * TICKS) {
                    val tone = tones[symbols[sent / TICKS]]
                    val from = sent % TICKS * TICK_BYTES
                    tone.copyInto(out, offset, from, from + TICK_BYTES)
                    sent++
                    completed = sent == SYMBOLS * TICKS
                    if (completed) emitted = true
                }
            }
            return out
        }

    }

    /** Per-input history. A digital probe observes the modem separately from the output writer. */
    class Detector(private val symbols: IntArray, private val local: Boolean = false) {
        private val power = DoubleArray(frequencies.size)
        private val history = IntArray(SYMBOLS * (TICKS + if (local) 1 else 0)) { -1 }
        private var position = 0
        private var ticks = 0
        private var tonesSeen = 0
        var peakRms = 0
            private set
        @Volatile var best = 0
            private set

        fun stats() = "ticks=$ticks rmsMax=$peakRms tones=$tonesSeen best=$best/$SYMBOLS"

        fun reset() {
            position = 0
            history.fill(-1)
            ticks = 0
            tonesSeen = 0
            peakRms = 0
            best = 0
        }

        fun accept(pcm: ByteArray): Boolean {
            require(pcm.size % TICK_BYTES == 0)
            for (offset in pcm.indices step TICK_BYTES) if (acceptTick(pcm, offset)) return true
            return false
        }

        fun acceptTick(input: ByteArray?, offset: Int): Boolean {
            val tone = if (input == null) -1 else detect(input, offset)
            history[position] = tone
            if (tone >= 0) tonesSeen++
            ticks++
            position = (position + 1) % history.size
            // A tap may lose or repeat 10 ms blocks. Never stretch the remote verifier.
            return matches(TICKS) || (local && (matches(TICKS - 1) || matches(TICKS + 1)))
        }

        private fun matches(width: Int): Boolean {
            var index = (position + history.size - SYMBOLS * width) % history.size
            var matched = 0
            for (symbol in symbols) {
                var hits = 0
                for (j in 0 until width) {
                    if (history[index] == symbol) hits++
                    if (++index == history.size) index = 0
                }
                if (hits * 2 >= width) matched++
            }
            if (matched > best) best = matched
            return matched >= SYMBOLS - 1
        }

        // A low-level digital copy can have a large DC offset. Require a purer
        // narrowband peak for quiet taps. Acoustic and translated thresholds stay fixed.
        private fun detect(pcm: ByteArray, offset: Int): Int {
            var sum = 0.0
            var energy = 0.0
            for (i in offset until offset + TICK_BYTES step 2) {
                val sample = (pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)
                sum += sample
                energy += sample.toDouble() * sample
            }
            val dc = if (local) sum / SAMPLES else 0.0
            energy -= dc * sum
            peakRms = maxOf(peakRms, kotlin.math.sqrt(energy / SAMPLES).toInt())
            val weak = energy < 64.0 * 64 * SAMPLES
            if (weak && (!local || energy < 6.0 * 6 * SAMPLES)) return -1
            for (f in frequencies.indices) {
                var a = 0.0
                var b = 0.0
                val coefficient = coefficients[f]
                for (i in offset until offset + TICK_BYTES step 2) {
                    val sample = (pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)
                    val next = sample - dc + coefficient * a - b
                    b = a
                    a = next
                }
                power[f] = a * a + b * b - coefficient * a * b
            }
            var best = 0
            for (i in 1 until power.size) if (power[i] > power[best]) best = i
            val threshold = if (weak) 0.23 else 0.15
            return if (power[best] > energy * SAMPLES * threshold) best else -1
        }
    }

    companion object {
        const val TIMEOUT_MS = 15_000L
        private const val BURST_MS = 3_000L
        private const val SYMBOLS = 9
        private const val TICKS = 16
        private const val SAMPLES = AudioBridge.SAMPLE_RATE / 100
        private const val TICK_BYTES = 2 * SAMPLES
        private val frequencies = intArrayOf(550, 850, 1050, 1350, 1550, 1850, 2150, 2450)
        private val coefficients = DoubleArray(frequencies.size) {
            2 * cos(2 * PI * frequencies[it] / AudioBridge.SAMPLE_RATE)
        }
        // Single notes with 10 ms fades and a peak below -18 dBFS.
        private val tones = frequencies.map { hz ->
            val count = SAMPLES * TICKS
            val pcm = ByteArray(count * 2)
            for (i in 0 until count) {
                val fade = minOf(i, count - i - 1, SAMPLES).toDouble() / SAMPLES
                val sample = (3900 * fade * sin(2 * PI * hz * i / AudioBridge.SAMPLE_RATE)).toInt()
                pcm[2 * i] = sample.toByte()
                pcm[2 * i + 1] = (sample shr 8).toByte()
            }
            pcm
        }
    }
}
