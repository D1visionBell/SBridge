package app.sbridge.android

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class DigitalCalibrationTest {
    private val quiet = ByteArray(AudioBridge.FRAME_BYTES)
    private fun simulate(translated: Boolean, monitor: Boolean, flow: Boolean, seed: Int = 1): DigitalCalibration {
        val session = DigitalCalibration(1, Random(seed))
        val queue = java.util.ArrayDeque<ByteArray>()
        repeat(15) { queue.add(quiet) }
        val down = TelephonyPcm.converter(8000, false, quiet.size)!!
        val up = TelephonyPcm.converter(8000, true, quiet.size)!!
        for (now in 0L until 7800L step 20L) {
            val signal = session.toCellular(if (flow) quiet else null, now).copyOf()
            queue.add(signal)
            val echo = queue.removeFirst()
            val returned = up.convert(down.convert(echo))
            if (monitor) session.observeTap(returned, now)
            // Translate the four challenge notes with an independent frequency shifter.
            val remote = if (!translated) returned else {
                val shifted = ByteArray(echo.size)
                for (i in shifted.indices step 2) {
                    val value = (echo[i].toInt() and 255) or (echo[i+1].toInt() shl 8)
                    val x = (value * sin(2 * PI * 300 * i / 2 / 48000)).toInt()
                    shifted[i] = x.toByte()
                    shifted[i+1] = (x shr 8).toByte()
                }
                shifted
            }
            session.toReceiver(remote, now)
        }
        return session
    }

    @Test fun weakBiasedTapSurvivesDroppedTicksAndStillCannotVerifyRemote() {
        val s = DigitalCalibration(1, Random(45))
        s.openTap(16000)
        for (now in 0L until 4000L step 20L) {
            val signal = s.toCellular(quiet, now).copyOf()
            for (i in signal.indices step 2) {
                val x = (signal[i].toInt() and 255) or (signal[i+1].toInt() shl 8)
                val y = 520 + x / 180
                signal[i] = y.toByte()
                signal[i+1] = (y shr 8).toByte()
            }
            if (now >= 1600 && (now - 1600) % 160 == 0L)
                s.observeTap(signal.copyOf(signal.size / 2), now)
            else s.observeTap(signal, now)
            s.toReceiver(signal, now)
        }
        assertTrue(s.stats(), s.tap)
        assertFalse(s.translated)
        assertEquals(AudioBridge.CHECK_DIGITAL_LOCAL, s.result(7400))
    }

    @Test fun silenceNoiseAndAnUnrelatedSequenceDoNotPass() {
        val rng = Random(82)
        val s = DigitalCalibration(1, Random(4))
        val other = DigitalCalibration(2, Random(90))
        s.openTap(48000)
        for (now in 0L until 7800L step 20L) {
            s.toCellular(quiet, now)
            val signal = other.toCellular(quiet, now)
            if (now == 3900L) {
                s.finishTap(1000)
                assertEquals("silent", s.tapState)
                s.openTap(16000)
                assertEquals(0, s.tapScore)
            }
            s.observeTap(when {
                now < 3900 -> quiet
                now in 4600L..6040L -> signal
                else -> rng.nextBytes(quiet.size)
            }, now)
        }
        s.finishTap(1000)
        assertEquals("unmatched", s.tapState)
        assertNull(s.result(7500))
    }

    @Test fun secondMonitorCanRecoverAfterAnEmptyFirstCapture() {
        val s = DigitalCalibration(1, Random(90))
        s.openTap(48000)
        for (now in 0L until 7800L step 20L) {
            if (now == 3900L) {
                s.finishTap(0)
                assertEquals("no_data", s.tapState)
                s.openTap(16000)
            }
            val signal = s.toCellular(quiet, now)
            if (now >= 3900) s.observeTap(signal, now)
        }
        assertEquals("matched", s.tapState)
        assertEquals(AudioBridge.CHECK_DIGITAL_LOCAL, s.result(7500))
    }

    @Test fun ordinaryEchoIsNeverRemoteEvidence() {
        val s = simulate(translated = false, monitor = true, flow = true)
        assertTrue(s.emitted && s.tap && s.receiverFlow)
        assertFalse(s.translated)
        assertNull(s.result(7100))
        assertEquals(AudioBridge.CHECK_DIGITAL_LOCAL, s.result(7400))
        assertNull(s.result(8000))
    }

    @Test fun translatedResponseWorksWithoutAnUplinkTap() {
        val s = simulate(translated = true, monitor = false, flow = true)
        assertTrue(s.translated)
        assertFalse(s.tap)
        assertEquals(AudioBridge.CHECK_DIGITAL_REMOTE, s.result(7600))
    }

    @Test fun missingReceiverOrModemEvidenceIsInconclusive() {
        assertNull(simulate(true, true, false).result(7500))
        assertNull(simulate(false, false, true).result(7500))
        val s = DigitalCalibration(3)
        repeat(24) { s.toCellular(quiet, it * 20L) }
        assertFalse(s.receiverFlow)
    }

    @Test fun testDoesNotForwardLiveSamples() {
        val s = DigitalCalibration(1)
        val loud = ByteArray(quiet.size) { 33 }
        for (time in listOf(0L, 7500L, 10000L)) {
            assertArrayEquals(quiet, s.toCellular(loud, time))
            assertArrayEquals(quiet, s.toReceiver(loud, time))
        }
    }

    private fun armed(end: Boolean = false): CallAudioCalibration {
        val c = CallAudioCalibration()
        c.arm("receiver", digital = true, endAfterTest = end)
        assertFalse(c.accepts("receiver", false))
        assertFalse(c.accepts("other", true))
        c.bind("id", CallAudioCalibration.candidates(listOf(CallMedia.COC, CallMedia.GATT, CallMedia.WIFI),
            true, true), testPorts = true)
        return c
    }

    @Test fun pickerOnlyDismissesFinishedTestsAndDoesNotReuseAutoHangup() {
        val c = CallAudioCalibration()
        c.arm("receiver", digital = true, endAfterTest = true)
        c.dismissResult()
        assertTrue(c.accepts("receiver", true))
        c.bind("id", CallAudioCalibration.candidates(listOf(CallMedia.COC), true, true))
        c.dismissResult()
        assertTrue(c.running)
        c.fail("id")
        c.dismissResult()
        assertEquals(CallAudioCalibration.Phase.IDLE, c.phase)
        assertNull(c.progress())
        c.arm("receiver")
        assertFalse(c.endAfterTest || c.digital || c.comparing || c.micTrial || c.acoustic)
    }

    @Test fun progressChangesEvenWhenPhaseRepeatsAndKeepsTheFinalResults() {
        val c = armed(true)
        val first = c.progress()!!
        assertEquals(1, first.number)
        assertEquals(5, first.total)
        c.active("id", 100)
        c.played("id", 1200)
        assertTrue(c.progress()!!.played)
        c.advance()
        val second = c.progress()!!
        assertEquals(2, second.number)
        assertFalse(second.played)
        assertEquals(CallAudioCalibration.Outcome.INCONCLUSIVE, second.finished.single().outcome)
        assertTrue(first.finished.isEmpty())
        repeat(4) { c.active("id", 100); c.advance() }
        assertEquals(CallAudioCalibration.Phase.FAILED, c.phase)
        assertNull(c.progress()!!.current)
        assertEquals(5, c.progress()!!.finished.size)
        assertEquals(CallAudioCalibration.Outcome.NO_PLAYBACK, c.progress()!!.finished.last().outcome)
        c.arm("receiver", digital = true)
        assertNull(c.progress())
    }

    @Test fun noPlacementTestIsBoundedAndInternalChecksNeverPassAsVerified() {
        val c = armed(true)
        var count = 0
        while (c.route != null) {
            assertEquals(CallMedia.COC, c.route?.media)
            assertEquals(HandsetMethod.MUTE, c.route?.method)
            c.active("id", 100)
            assertFalse(c.played("id", 200))
            assertFalse(c.digitalCheck("id", AudioBridge.CHECK_DIGITAL_LOCAL,
                if (c.route?.normal == false) DirectCallPaths.NONE else DirectCallPaths.BOTH))
            assertTrue(c.played("id", 7300))
            assertFalse(c.directionsVerified)
            assertTrue(c.verifiedCandidate())
            count++
            c.advance()
        }
        assertEquals(5, count)
        assertNull(c.backup())
        assertFalse(checkNotNull(c.confirm()).normal)
        assertEquals(CallAudioCalibration.Phase.INTERNAL, c.phase)
        assertEquals(5, c.progress()!!.finished.count { it.outcome == CallAudioCalibration.Outcome.INTERNAL })
        assertTrue(c.endAfterTest)
        c.arm("receiver")
        assertFalse(c.endAfterTest)
        assertFalse(c.digital)
    }

    @Test fun remoteResultOutranksLocalAndNeverUsesLocalBackup() {
        val c = armed()
        while (c.route != null) {
            val remote = c.route?.sim == SimPath.TX
            c.active("id", 0)
            assertFalse(c.played("id", 1300))
            assertFalse(c.digitalCheck("wrong", AudioBridge.CHECK_DIGITAL_REMOTE, DirectCallPaths.NONE))
            assertFalse(c.loopsMatched("id", DirectCallPaths.NONE))
            assertTrue(c.digitalCheck("id",
                if (remote) AudioBridge.CHECK_DIGITAL_REMOTE else AudioBridge.CHECK_DIGITAL_LOCAL,
                if (remote) DirectCallPaths.BOTH else DirectCallPaths.NONE))
            assertEquals(remote, c.directionsVerified)
            assertTrue(c.verifiedCandidate())
            c.advance()
        }
        assertNull(c.backup())
        assertEquals(SimPath.TX, c.confirm()?.sim)
        assertEquals(CallAudioCalibration.Phase.PASSED, c.phase)
        assertFalse(c.endAfterTest)
    }

    @Test fun playbackAndMonitorMustBelongToOneActivation() {
        val c = armed(true)
        c.active("id", 0)
        assertFalse(c.played("id", 900))
        c.active("id", 4000)
        assertFalse(c.digitalCheck("id", AudioBridge.CHECK_DIGITAL_REMOTE, DirectCallPaths.NONE))
        assertFalse(c.played("id", 4500))
        assertFalse(c.played("id", 12500))
        assertFalse(c.verifiedCandidate())
        c.cancel()
        assertFalse(c.endAfterTest)
        assertFalse(c.digital)
        assertFalse(c.played("id", 5200))
        assertNull(c.confirm())
    }
}
