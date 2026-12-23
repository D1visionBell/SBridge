package app.sbridge.android

import org.junit.Assert.*
import org.junit.Test

class PezhvakTest {
    @Test fun resumeReceiptIsScopedToLiveLinkCallAndWindow() {
        val first = ReceiverLink("sender")
        first.acknowledgedResume("a", false, 1000)
        assertEquals(false, first.resumeReply("a", 5500))
        assertNull(first.resumeReply("b", 5500))
        assertNull(ReceiverLink("sender").resumeReply("a", 5500))
        assertNull(first.resumeReply("a", 13_001))
        first.acknowledgedResume("b", true, 14_000)
        assertEquals(true, first.resumeReply("b", 14_500))
    }

    private val speech = ByteArray(AudioBridge.FRAME_BYTES) { if (it % 2 == 0) 0 else 3 }
    private val silence = ByteArray(AudioBridge.FRAME_BYTES)

    private fun capture(mic: PezhvakMic, started: Long) {
        repeat(9) { mic.sent(speech, started + 20 * it) }
        assertTrue(mic.hasSpeech)
        assertNull(mic.capture(silence, started + 200))
        repeat(259) { assertNull(mic.capture(speech, started + 500 + 20 * it)) }
        val one = mic.capture(speech, started + 5680)
        assertEquals(AudioBridge.FRAME_BYTES * 260, one?.size)
        assertNull(mic.capture(speech, started + 5700))
    }

    @Test fun noLiveAudioUntilAcceptedAndNoEvidenceFromSilenceOrStaleFrames() {
        val mic = PezhvakMic("72", 100)
        assertFalse(mic.transmitting(100))
        assertFalse(mic.accept(99))
        assertTrue(mic.accept(150))
        assertFalse(mic.accept(151))
        repeat(30) { mic.sent(speech, 149); mic.sent(silence, 160L + it * 20) }
        repeat(8) { mic.sent(speech, 1000L + it * 20) }
        mic.sent(speech, 1800)
        assertFalse(mic.hasSpeech)
        assertEquals(GuidedNumber.Answer.IGNORED, mic.resolve(27, true, 6000))
        assertFalse(mic.transmitting(150 + PezhvakMic.SPEAK_MS))
        assertFalse(PezhvakMic("72", 0).accept(PezhvakMic.ACCEPT_MS))
    }

    @Test fun echoAmbiguousSpeechLateAndDuplicateRepliesCannotPass() {
        for ((value, answer) in listOf(72 to GuidedNumber.Answer.SPOKEN_WRONG,
            null to GuidedNumber.Answer.UNCLEAR, 27 to GuidedNumber.Answer.CORRECT)) {
            val mic = PezhvakMic("72", 0)
            assertTrue(mic.accept(100))
            capture(mic, 100)
            assertEquals(answer, mic.resolve(value, true, 6000))
            assertEquals(value == 27, mic.verified)
            assertFalse(mic.transmitting(6001))
            assertEquals(GuidedNumber.Answer.IGNORED, mic.resolve(27, true, 6001))
        }
        val late = PezhvakMic("72", 0)
        late.accept(0)
        capture(late, 0)
        assertEquals(GuidedNumber.Answer.IGNORED, late.resolve(27, true, PezhvakMic.SPEAK_MS))
        assertFalse(late.verified)
    }

    @Test fun liveTestRequiresBothTurnsInTheSameActivation() {
        val c = CallAudioCalibration()
        val route = CallAudioCalibration.Route(true, CallMedia.COC)
        c.arm("receiver", guidedNumber = true, requireMic = true)
        c.bind("call", listOf(route))
        val n = GuidedNumber(ByteArray(GuidedNumber.BANK_BYTES), 0, 72)
        c.active("call", 0, n)
        assertNull(n.requestMicrophone(0))
        repeat(320) { n.outgoing(900L + it * 20) }
        c.played("call", 8000)
        c.answerNumber("call", n, '7', 8500)
        c.answerNumber("call", n, '2', 8600)
        assertEquals(GuidedNumber.Answer.CORRECT, c.spokenNumber("call", n, 72, true, 13000))
        assertFalse(c.directionsVerified)
        assertNull(c.confirm())
        val mic = checkNotNull(n.requestMicrophone(13100))
        assertNull(n.requestMicrophone(13101))
        assertTrue(mic.accept(24000))
        capture(mic, 24000)
        val expected = mic.digits.reversed().toInt()
        assertNotEquals(72, expected)
        assertNotEquals(27, expected)
        assertEquals(GuidedNumber.Answer.IGNORED, c.spokenNumber("other", n, expected, true, 30100))
        assertNull(c.confirm())
        assertEquals(GuidedNumber.Answer.CORRECT, c.spokenNumber("call", n, expected, true, 30100))
        assertEquals(route, c.confirm())
        assertTrue(c.micPassed)
        c.cancel()
        assertFalse(c.micPassed)
    }

    @Test fun cancellingAndUnavailableRecognizerNeverVerify() {
        val mic = PezhvakMic("81", 0)
        mic.accept(10)
        capture(mic, 10)
        assertEquals(GuidedNumber.Answer.UNAVAILABLE, mic.resolve(18, false, 7000))
        assertFalse(mic.verified)
        val cancelled = PezhvakMic("81", 0)
        cancelled.accept(10)
        repeat(10) { cancelled.sent(speech, 20L * it + 20) }
        cancelled.discard()
        assertFalse(cancelled.transmitting(250))
        assertEquals(GuidedNumber.Answer.IGNORED, cancelled.resolve(18, true, 4000))
    }

    @Test fun onlyConsecutiveFreshMissingPacketReportsCanRepairLiveTest() {
        val mic = PezhvakMic("81", 0)
        mic.accept(0)
        fun report(window: Int, expected: Boolean = true, ready: Int = 1) =
            mic.observe(1, ready, window, 3000L * window, true, true, 0, expected)
        assertFalse(report(1))
        assertFalse(report(2, expected = false))
        assertFalse(report(3))
        assertFalse(report(4, ready = 2))
        assertTrue(report(4))
        assertEquals(LiveCallHealth.Gap.UPLINK, mic.gap)
        assertFalse(report(5))
        val quiet = PezhvakMic("81", 0)
        quiet.accept(0)
        for (window in 1..5) {
            val now = window * 3000L
            assertFalse(quiet.observe(1, 1, window, now, true, true, now - 20, true))
        }
        assertNull(quiet.gap)
    }

    @Test fun preflightRejectsStaleWrongOrDuplicateDeviceResponses() {
        val link = ReceiverLink("selected")
        val run = PezhvakDoctor(link.id, "request", null, 0)
        run.pending = link
        assertFalse(run.receive(ReceiverLink(link.id), "request", true, false, true))
        assertFalse(run.receive(link, "other", true, false, true))
        assertEquals(Pezhvak.OFFLINE, run.result(null, false, true).first())
        assertTrue(run.receive(link, "request", false, true, false))
        assertFalse(run.receive(link, "request", true, false, true))
        assertEquals(listOf(Pezhvak.MIC, Pezhvak.RECEIVER_POWER, Pezhvak.ALERTS), run.result(null, false, true))
        run.pending = ReceiverLink(link.id)
        assertTrue(run.receive(run.pending!!, "request", true, false, true))
        run.reconnected = true
        assertEquals(Pezhvak.MEDIA, run.result(Pezhvak.MEDIA, false, true).first())
        assertEquals(Pezhvak.REPAIRED, run.result(null, false, true).first())
    }
}
