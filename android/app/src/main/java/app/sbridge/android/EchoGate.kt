package app.sbridge.android

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/*
 * Adapted from Tether's EchoGate (android/helper/.../EchoGate.kt), MIT License,
 * Copyright (c) 2026 The Tether authors. Changes for SBridge: PCM16 ByteArray frames at
 * 48 kHz instead of ShortArray, an uplink-generation reset, and evidence accessors instead
 * of JSON. The level-correlation algorithm and constants are Tether's.
 *
 * Second echo stage behind CallEchoFilter: the filter subtracts a sample-coherent copy of the
 * injected voice from the captured downlink, but a HAL that resamples or processes the injected
 * signal decorrelates that copy. This gate works on 10 ms block levels instead: it learns whether
 * captured levels follow injected levels at a fixed lag (0-400 ms), and once correlation is strong
 * it ducks captured blocks that are not clearly louder than the expected echo by 20 dB, so far-end
 * double-talk still passes. With no echo it never engages; if CallEchoFilter already removed the
 * echo, it sees no correlation and stays out.
 */
internal class EchoGate(private val rate: Int = AudioBridge.SAMPLE_RATE) {
    private val block = maxOf(1, rate / 100)
    private val ring = FloatArray(RING)
    private var written = 0L          // samples of reference seen
    private var acc = 0.0             // sum of squares of the block being filled
    private var accN = 0
    private var generation = -1

    private val n = DoubleArray(MAX_LAG + 1)
    private val sx = DoubleArray(MAX_LAG + 1)
    private val sy = DoubleArray(MAX_LAG + 1)
    private val sxx = DoubleArray(MAX_LAG + 1)
    private val syy = DoubleArray(MAX_LAG + 1)
    private val sxy = DoubleArray(MAX_LAG + 1)

    /** Whether the echo was found and is being cut. */
    @Volatile var engaged = false; private set
    /** The delay that correlates best, in blocks of 10 ms (-1 before any speech). */
    @Volatile var lag = -1; private set
    /** Its correlation, and how much quieter the echo is than the injected voice (dB, ≤ 0 usually). */
    @Volatile var r = 0.0; private set
    @Volatile var levelDb = 0.0; private set
    /** Blocks of the capture turned down so far, and the highest correlation seen (for evidence). */
    @Volatile var cutBlocks = 0; private set
    @Volatile var bestR = 0.0; private set
    private var gain = 1.0
    private var hold = 0

    @Synchronized
    private fun reset(callGeneration: Int) {
        generation = callGeneration
        written = 0; acc = 0.0; accN = 0
        n.fill(0.0); sx.fill(0.0); sy.fill(0.0); sxx.fill(0.0); syy.fill(0.0); sxy.fill(0.0)
        engaged = false; lag = -1; r = 0.0; levelDb = 0.0; cutBlocks = 0; bestR = 0.0
        gain = 1.0; hold = 0
    }

    /** What the inject track was given, in order (the uplink worker, after each frame is built). */
    @Synchronized fun reference(callGeneration: Int, pcm: ByteArray) {
        if (generation != callGeneration) reset(callGeneration)
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until samples.remaining()) {
            val v = samples.get(i).toDouble(); acc += v * v
            if (++accN == block) {
                ring[((written / block) % RING).toInt()] = db(acc / block).toFloat()
                written += block; acc = 0.0; accN = 0
            }
        }
    }

    /**
     * A frame just captured (the downlink worker, after CallEchoFilter), [played]: the inject
     * track's play position now, in samples at [rate] (-1 when unknown: the gate then stays out).
     * Changes [pcm] in place when the echo is cut. Returns true if any block was cut.
     */
    @Synchronized fun process(callGeneration: Int, pcm: ByteArray, played: Long): Boolean {
        if (generation != callGeneration) reset(callGeneration)
        if (played < 0) return false
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val len = samples.remaining()
        val blocks = len / block
        val cutBefore = cutBlocks
        for (b in 0 until blocks) {
            val off = b * block
            var e = 0.0
            for (i in off until off + block) { val v = samples.get(i).toDouble(); e += v * v }
            val y = db(e / block)
            // The block captured (blocks - 1 - b) blocks before the frame's end, when the track had played about this far.
            val at = played / block - (blocks - 1 - b)
            learn(at, y)
            apply(samples, off, at, y)
        }
        return cutBlocks > cutBefore
    }

    private fun refAt(index: Long): Float? {
        val have = written / block
        if (index < 0 || index >= have || index < have - RING) return null
        return ring[(index % RING).toInt()]
    }

    private fun learn(at: Long, y: Double) {
        // The far end talking over the echo says nothing about it: once found, such blocks are not learnt from
        // (they would wear the correlation down and lose the echo for the quiet that follows).
        if (engaged && lag >= 0 && y >= expectedEcho(at) + MARGIN_DB) return
        var best = -1; var bestCorr = -2.0
        for (l in 0..MAX_LAG) {
            val x = refAt(at - l)?.toDouble() ?: continue
            if (x < SPEECH_DB) continue
            n[l] = n[l] * KEEP + 1; sx[l] = sx[l] * KEEP + x; sy[l] = sy[l] * KEEP + y
            sxx[l] = sxx[l] * KEEP + x * x; syy[l] = syy[l] * KEEP + y * y; sxy[l] = sxy[l] * KEEP + x * y
        }
        for (l in 0..MAX_LAG) {
            if (n[l] < MIN_BLOCKS) continue
            val c = corr(l)
            if (c > bestCorr) { bestCorr = c; best = l }
        }
        if (best < 0) return
        lag = best; r = bestCorr; levelDb = (sy[best] - sx[best]) / n[best]
        bestR = max(bestR, bestCorr)
        if (!engaged && bestCorr >= ON_R) engaged = true
        else if (engaged && bestCorr < OFF_R) engaged = false
    }

    private fun corr(l: Int): Double {
        val m = n[l]
        val cov = sxy[l] / m - (sx[l] / m) * (sy[l] / m)
        val vx = sxx[l] / m - (sx[l] / m).let { it * it }
        val vy = syy[l] / m - (sy[l] / m).let { it * it }
        // A reference that barely varies (a steady tone) says nothing about an echo.
        if (vx < MIN_VAR || vy < MIN_VAR) return 0.0
        return cov / sqrt(vx * vy)
    }

    /** The loudest the echo can be around the learnt delay (±10 ms: the play position moves in steps), in dB. */
    private fun expectedEcho(at: Long): Double {
        var x = Double.NEGATIVE_INFINITY
        for (l in maxOf(0, lag - 1)..minOf(MAX_LAG, lag + 1)) refAt(at - l)?.let { x = max(x, it.toDouble()) }
        return x + levelDb
    }

    private fun apply(buf: java.nio.ShortBuffer, off: Int, at: Long, y: Double) {
        var target = 1.0
        if (engaged && lag >= 0) {
            val echo = expectedEcho(at)
            if (echo - levelDb >= SPEECH_DB - 10 && y < echo + MARGIN_DB) hold = HOLD_BLOCKS
            if (hold > 0) { hold--; target = CUT; cutBlocks++ }
        }
        if (target == 1.0 && gain == 1.0) return
        // A ramp across the block: no click where the cut starts or ends.
        val from = gain
        for (i in 0 until block) {
            val g = from + (target - from) * (i + 1) / block
            buf.put(off + i, (buf.get(off + i) * g).toInt().coerceIn(-32768, 32767).toShort())
        }
        gain = target
    }

    val found get() = bestR >= ON_R
    val lagMs get() = lag * 10
    val cutMs get() = cutBlocks * 10

    companion object {
        /** Blocks of reference kept: more than [MAX_LAG] plus the frame. */
        const val RING = 64
        /** The longest delay looked at, in 10 ms blocks. */
        const val MAX_LAG = 40
        /** Injected blocks at or above this level are speech (RMS 300 → 49.5 dB, Tether UplinkCheck.SPEECH_RMS). */
        val SPEECH_DB = 20 * log10(300.0)
        /** Forgetting per speech block: about 5 s of the client talking. */
        const val KEEP = 0.998
        /** Speech blocks (weighted) before a delay is judged: about 1.5 s of the client talking. */
        const val MIN_BLOCKS = 150.0
        const val ON_R = 0.7
        /** Let go only when the echo is clearly gone (another inject path, say): far end speech is not learnt from. */
        const val OFF_R = 0.3
        /** A captured block this much louder than the expected echo is the far end talking: it passes. */
        const val MARGIN_DB = 6.0
        /** The cut: -20 dB. */
        const val CUT = 0.1
        /** The cut lasts this many blocks after the echo was last expected (its tail). */
        const val HOLD_BLOCKS = 3
        private const val MIN_VAR = 4.0
        private fun db(meanSquare: Double) = 10 * log10(meanSquare + 1.0)
    }
}
