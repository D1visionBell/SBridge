package app.sbridge.receiver

import app.sbridge.android.Pezhvak
import org.junit.Assert.*
import org.junit.Test

class PezhvakReportTest {
    @Test fun onlyAnInterruptedAuthorizedIdleTunnelCanRepair() {
        for (tunnel in TunnelState.entries) {
            assertEquals(tunnel == TunnelState.BLOCKED, tunnel.canRepair(linked = true, allowed = true, callBusy = false))
            assertFalse(tunnel.canRepair(linked = false, allowed = true, callBusy = false))
            assertFalse(tunnel.canRepair(linked = true, allowed = false, callBusy = false))
            assertFalse(tunnel.canRepair(linked = true, allowed = true, callBusy = true))
        }
    }

    @Test fun lostAcknowledgementHasBoundedRetriesAndHangupWins() {
        val recovery = ReceiverCallRecovery("call", 15_000)
        recovery.requested = true
        assertEquals(1500L, recovery.retryDelay())
        assertEquals(3000L, recovery.retryDelay())
        assertNull(recovery.retryDelay())
        recovery.newLink()
        assertEquals("call_resume", recovery.nextCommand(6000))
        assertTrue(recovery.queueEnd("call", 7000))
        assertNull(recovery.retryDelay())
        assertEquals("call_end", recovery.nextCommand(8000))
    }

    @Test fun tunnelRepairStopsAfterThreeAttempts() {
        val tries = TunnelRetries()
        for (delay in listOf(1500L, 4000L, 10000L)) {
            assertEquals(delay, tries.delay)
            assertTrue(tries.take())
        }
        assertNull(tries.delay)
        assertFalse(tries.take())
        tries.reset()
        assertEquals(1500L, tries.delay)
    }

    @Test fun onlyFreshSpeechAfterConsentAndValidPromptCanLeaveTheReceiver() {
        val invite = PezhvakTurn.Invite
        assertSame(invite, invite.prompt("72", 100))
        assertFalse(invite.permitsAudio(101))
        val pending = PezhvakTurn.Pending
        assertFalse(pending.permitsAudio(101))
        for (invalid in listOf("", "17 ", "۰۷", "00", "01", "99", "123", "ab")) {
            assertSame(pending, pending.prompt(invalid, 100))
        }
        val speech = pending.prompt("72", 100)
        assertSame(speech, speech.prompt("23", 110))
        assertFalse(speech.permitsAudio(99))
        assertTrue(speech.permitsAudio(100))
        assertTrue(speech.permitsAudio(18_099))
        assertFalse(speech.permitsAudio(18_100))
    }

    @Test fun onlyTypedFinalResultsAndOptionalWarningsAreAccepted() {
        assertEquals(listOf(Pezhvak.REPAIRED, Pezhvak.POWER, Pezhvak.ALERTS),
            Pezhvak.read("REPAIRED,POWER,ALERTS"))
        for (invalid in listOf("", "CHECKING", "ALERTS", "READY,MIC", "READY,arbitrary", "READY,")) {
            assertNull(Pezhvak.read(invalid))
        }
    }
}
