package app.sbridge.android

import org.junit.Assert.*
import org.junit.Test

class HandsetCalibrationTest {
    private val normal = CallAudioCalibration.Route(true, CallMedia.COC)
    private val test = CallAudioCalibration()

    private fun start(redirect: Boolean = true) {
        test.arm("peer", compare = true)
        test.bind("call", CallAudioCalibration.candidates(listOf(CallMedia.COC, CallMedia.GATT), true, redirect))
    }

    private fun pass(loss: Int = 0, paths: DirectCallPaths = DirectCallPaths.UNKNOWN) {
        test.active("call", 0)
        repeat(100) { test.packet(it >= loss) }
        test.played("call", 5_000)
        test.speak("call")
        test.played("call", 13_000)
        assertTrue(test.reached("call", 14_000, paths))
        assertTrue(test.verifiedCandidate())
        assertFalse(test.verifiedCandidate())
        test.advance()
    }

    @Test fun twoWayRedirectWithBothDirectPathsGoneWinsOverLowerLoss() {
        start()
        pass(0, DirectCallPaths.BOTH)
        pass(5, DirectCallPaths.NONE)
        pass(0, DirectCallPaths.NONE)
        test.advance()
        assertEquals(normal.copy(normal = false, method = HandsetMethod.MUTE), test.confirm())
    }

    @Test fun isolationPreferenceIsIndependentOfModeAndMuteLevel() {
        start()
        pass(0, DirectCallPaths.MICROPHONE)
        pass(0, DirectCallPaths.UNKNOWN)
        pass(3, DirectCallPaths.NONE)
        test.advance()
        assertEquals(normal.copy(method = HandsetMethod.LOW), test.confirm())
    }

    @Test fun aOneWayIsolatedAttemptCannotReplaceAConfirmedResult() {
        start()
        pass(1, DirectCallPaths.BOTH)
        test.active("call", 0)
        test.speak("call")
        assertFalse(test.reached("call", 14_000, DirectCallPaths.NONE))
        assertFalse(test.verifiedCandidate())
        test.advance()
        pass(0, DirectCallPaths.PLAYBACK)
        test.advance()
        assertEquals(normal.copy(method = HandsetMethod.MUTE), test.confirm())
    }

    @Test fun allMethodsRunAndMoreReliableFullMuteWins() {
        start()
        assertEquals(normal.copy(method = HandsetMethod.MUTE), test.route)
        pass(4)
        assertNull(test.confirm())
        val redirect = normal.copy(normal = false, method = HandsetMethod.MUTE)
        assertEquals(redirect, test.route)
        pass(1)
        assertEquals(HandsetMethod.LOW, test.route?.method)
        pass()
        assertEquals(HandsetMethod.GAIN, test.route?.method)
        pass()
        assertNull(test.route)
        assertEquals(redirect, test.confirm())
        assertEquals(CallAudioCalibration.Phase.PASSED, test.phase)
    }

    @Test fun failedFinalCandidateKeepsEarlierVerifiedMinimum() {
        start(false)
        test.advance()
        pass()
        test.advance()
        assertEquals(normal.copy(method = HandsetMethod.LOW), test.confirm())
    }

    @Test fun gainWinsOnlyWithCompleteEvidenceAndCanFallBackToAnotherLink() {
        start(false)
        repeat(3) { test.advance() }
        assertEquals(CallMedia.GATT, test.route?.media)
        repeat(2) { test.advance() }
        test.active("call", 0)
        test.speak("call")
        test.reached("call", 14_000)
        assertFalse(test.verifiedCandidate())
        assertNull(test.confirm())
        pass()
        assertEquals(normal.copy(media = CallMedia.GATT, method = HandsetMethod.GAIN), test.confirm())
    }

    @Test fun takeoverOrCancellationDiscardsPendingSelectionAndConsent() {
        start()
        pass()
        test.cancel()
        assertFalse(test.hasWinner)
        assertFalse(test.running)
        assertNull(test.confirm())
        assertFalse(test.played("call", 20_000))
        test.arm("other")
        test.bind("local", listOf(normal))
        assertEquals(HandsetMethod.DEFAULT, test.route?.method)
    }

    @Test fun oldProfilesRoundTripAndReducedMethodsCannotSpillOntoOtherRoutes() {
        assertEquals(normal, CallAudioCalibration.decode(normal.encode()))
        for (method in HandsetMethod.entries) {
            val route = normal.copy(method = method)
            assertEquals(route, CallAudioCalibration.decode(route.encode()))
            assertEquals(method, route.methodFor(true, CallMedia.COC))
            assertEquals(HandsetMethod.DEFAULT, route.methodFor(false, CallMedia.COC))
            assertEquals(HandsetMethod.DEFAULT, route.methodFor(true, CallMedia.GATT))
            val request = AudioBridge.CallStart(AudioBridge.MODE_IN_CALL, true, true, method = method)
            assertEquals(request, AudioBridge.CallStart.decode(request.encode()))
            if (method.reduced) {
                assertNull(AudioBridge.CallStart.decode(request.copy(micTrial = true).encode()))
                assertNull(AudioBridge.CallStart.decode(request.copy(isolateHandset = false).encode()))
                assertNull(AudioBridge.CallStart.decode(request.copy(mode = AudioBridge.MODE_REDIRECT).encode()))
                assertNull(CallAudioCalibration.decode(route.copy(normal = false).encode()))
            }
        }
        assertNull(CallAudioCalibration.decode(normal.encode() + "|99"))
        assertNull(CallAudioCalibration.decode(normal.encode() + "|2|3"))
    }

    @Test fun onlyAnOwnedLiveCallCanKeepHandsetControls() {
        val active = RelayService.Call("call", "", 0, "active")
        assertTrue(active.keepsReceiverControls(owned = true, localAudioActive = false))
        assertFalse(active.keepsReceiverControls(owned = false, localAudioActive = false))
        assertFalse(active.keepsReceiverControls(owned = true, localAudioActive = true))
        assertTrue(active.copy(state = "dialing", fromReceiver = true).keepsReceiverControls(true, false))
        for (state in listOf("ringing", "held", "ended", "dialing")) {
            assertFalse(active.copy(state = state).keepsReceiverControls(true, false))
        }
    }

    private class Ports : CallMicGain.Ports {
        var active = 11
        var gain = 300
        var ignore = false
        var writable = true
        var min = -8000
        override fun activeMic() = active
        override fun read(id: Int) = CallMicGain.Level(gain, min, 1200, 100)
        override fun write(id: Int, level: Int) {
            check(writable && id == 11)
            if (!ignore) gain = level
        }
    }

    @Test fun gainMustBeConfirmedAndRestoredOnOriginalPortEvenAfterRouteChange() {
        val ports = Ports()
        val control = CallMicGain(ports)
        control.attenuate()
        assertEquals(-5700, ports.gain)
        assertTrue(control.verified())
        ports.active = 15
        assertFalse(control.verified())
        ports.writable = false
        assertFalse(control.restore())
        assertTrue(control.pending)
        ports.writable = true
        assertTrue(control.restore())
        assertEquals(300, ports.gain)
        assertFalse(control.pending)
        assertTrue(control.restore())
    }

    @Test fun unavailableOrIgnoredGainNeverPasses() {
        val ports = Ports()
        val control = CallMicGain(ports)
        ports.ignore = true
        assertThrows(IllegalStateException::class.java) { control.attenuate() }
        assertFalse(control.pending)
        ports.ignore = false
        ports.min = -1000
        assertThrows(IllegalStateException::class.java) { control.attenuate() }
        assertFalse(control.pending)
        assertEquals(300, ports.gain)
        assertEquals(-6200, CallMicGain.Level(0, -8000, 1000, 300).target())
        assertNull(CallMicGain.Level(0, -8000, 1000, 0).target())
    }
}
