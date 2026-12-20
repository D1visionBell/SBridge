package app.sbridge.android

import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class AcousticCalibrationTest {
    private val routes = CallAudioCalibration.candidates(listOf(CallMedia.COC), true, true)
    private fun session(seed: Int = 51) = AcousticCalibration(1, Random(seed))

    private fun roundTrip(leg: AcousticCalibration.Leg, delay: Int, size: Int, rate: Int, loseFirst: Boolean = false) {
        val step = size * 500 / AudioBridge.SAMPLE_RATE
        val down = TelephonyPcm.converter(rate, false, size)
        val up = TelephonyPcm.converter(rate, true, size)
        val queue = ArrayDeque<ByteArray>()
        repeat(delay / step) { queue.add(ByteArray(size)) }
        val random = Random(23)
        for (now in 0 until 15000 step step) {
            val returned = queue.removeFirst()
            for (i in returned.indices step 2) {
                val x = (returned[i].toInt() and 255) or (returned[i+1].toInt() shl 8)
                val noisy = x / 8 + random.nextInt(-95, 96)
                returned[i] = noisy.toByte()
                returned[i + 1] = (noisy shr 8).toByte()
            }
            val sent = leg.process(returned, now.toLong()).copyOf()
            if (loseFirst && now < 5500 || (now / step) % 17 == 0) sent.fill(0)
            val narrow = down?.convert(sent) ?: sent
            queue.add((up?.convert(narrow) ?: narrow).copyOf())
            if (leg.matched) return
        }
    }

    @Test fun noSpeechNeededThroughNarrowbandWithLossNoiseAndDelay() {
        for (rate in listOf(8000, 16000, 48000)) {
            val session = session(rate)
            roundTrip(session.receiver, 360, AudioBridge.FRAME_BYTES, rate)
            assertTrue(session.receiver.matched)
            assertFalse(session.verified)
            roundTrip(session.cellular, 760, AudioBridge.FRAME_BYTES, rate)
            assertTrue(session.verified)
        }
    }

    @Test fun wifiHalfFramesAndMissedFirstBurstRecover() {
        val session = session()
        roundTrip(session.receiver, 270, LanPcm.FRAME_BYTES, 8000, loseFirst = true)
        assertTrue(session.receiver.matched)
        assertFalse(session.verified)
    }

    @Test fun missingAudioSilenceAndUnrelatedSignalsNeverPass() {
        val steady = ByteArray(AudioBridge.FRAME_BYTES)
        for (i in steady.indices step 2) {
            val s = (3000 * sin(2 * PI * 850 * (i / 2) / 48000)).toInt()
            steady[i] = s.toByte()
            steady[i+1] = (s shr 8).toByte()
        }
        val noise = Random(77)
        val test = session()
        val previous = session(123)
        for (now in 0L until 15000L step 20L) {
            val old = previous.receiver.process(null, now)
            test.receiver.process(old, now)
            val input = when ((now / 1200L).toInt() % 4) {
                0 -> steady
                1 -> null
                2 -> noise.nextBytes(steady.size)
                else -> ByteArray(steady.size)
            }
            test.cellular.process(input, now)
        }
        assertFalse(test.receiver.matched)
        assertFalse(test.cellular.matched)
    }

    @Test fun liveInputIsNeverForwardedAndBurstsAreBounded() {
        val test = session()
        val input = ByteArray(AudioBridge.FRAME_BYTES) { 43 }
        var a = 0
        var b = 0
        for (now in 0L until 20000L step 20L) {
            val rx = test.receiver.process(input, now)
            val tx = test.cellular.process(input, now)
            assertFalse(rx.contentEquals(input))
            assertFalse(tx.contentEquals(input))
            val first = rx.any { it != 0.toByte() }
            val second = tx.any { it != 0.toByte() }
            assertFalse(first && second)
            if (first) { assertTrue(now in 2500L until 8500L); a++ }
            if (second) { assertTrue(now in 8500L until 14500L); b++ }
        }
        assertEquals(144, a)
        assertEquals(144, b)
    }

    @Test fun onlyExplicitFullMuteRequestsCanStartTones() {
        val request = AudioBridge.CallStart(AudioBridge.MODE_IN_CALL, false, true, method = HandsetMethod.MUTE)
        assertTrue(request.allowsAcoustic(true))
        assertFalse(request.allowsAcoustic(false))
        assertFalse(request.copy(micTrial = true).allowsAcoustic(true))
        assertFalse(request.copy(isolateHandset = false).allowsAcoustic(true))
        for (method in HandsetMethod.entries)
            assertEquals(method == HandsetMethod.MUTE, request.copy(method = method).allowsAcoustic(true))
    }

    @Test fun comparisonRequiresFreshLoopResultAndKeepsIsolationRanking() {
        val c = CallAudioCalibration()
        c.arm("receiver", acoustic = true)
        assertFalse(c.accepts("other", true))
        assertFalse(c.accepts("receiver", false))
        c.bind("id", routes, testPorts = true)
        var count = 0
        while (c.route != null) {
            val route = checkNotNull(c.route)
            assertEquals(HandsetMethod.MUTE, route.method)
            c.active("id", 100)
            assertFalse(c.directionsVerified)
            c.speak("id")
            assertFalse(c.played("id", 6000))
            assertFalse(c.played("id", 16000))
            assertFalse(c.reached("id", 16000))
            assertFalse(c.loopsMatched("stale", DirectCallPaths.NONE))
            assertFalse(c.verifiedCandidate())
            assertTrue(c.loopsMatched("id", if (route.normal) DirectCallPaths.BOTH else DirectCallPaths.NONE))
            assertFalse(c.loopsMatched("id", DirectCallPaths.NONE))
            assertTrue(c.verifiedCandidate())
            count++
            c.advance()
        }
        assertEquals(5, count)
        assertFalse(checkNotNull(c.confirm()).normal)
        assertTrue(c.acoustic)
        assertFalse(c.running)
        c.arm("receiver", compare = true)
        assertFalse(c.acoustic)
        c.bind("id", routes)
        c.active("id", 0)
        assertFalse(c.loopsMatched("id", DirectCallPaths.NONE))
    }

    @Test fun cancellationAndLostReadinessInvalidateEvidence() {
        val c = CallAudioCalibration()
        c.arm("receiver", acoustic = true)
        c.bind("id", routes)
        c.active("id", 10)
        assertTrue(c.loopsMatched("id", DirectCallPaths.NONE))
        c.active("id", 100)
        assertFalse(c.verifiedCandidate())
        c.cancel()
        assertFalse(c.acoustic)
        assertFalse(c.loopsMatched("id", DirectCallPaths.NONE))
        assertNull(c.confirm())
    }

    @Test fun noMatchNeverCreatesWinnerOrBackup() {
        val c = CallAudioCalibration()
        c.arm("receiver", acoustic = true)
        c.bind("id", routes, testPorts = true)
        while (c.route != null) {
            c.active("id", 10)
            c.advance()
        }
        assertEquals(CallAudioCalibration.Phase.FAILED, c.phase)
        assertNull(c.confirm())
        assertNull(c.backup())
    }
}
