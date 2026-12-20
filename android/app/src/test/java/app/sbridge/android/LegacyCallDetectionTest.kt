package app.sbridge.android

import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyCallDetectionTest {
    private val idle = TelephonyManager.CALL_STATE_IDLE
    private val ringing = TelephonyManager.CALL_STATE_RINGING
    private val offhook = TelephonyManager.CALL_STATE_OFFHOOK

    @Test fun callbackStatesMapToBroadcastTokens() {
        assertEquals(TelephonyManager.EXTRA_STATE_RINGING, RelayService.callStateToken(ringing))
        assertEquals(TelephonyManager.EXTRA_STATE_OFFHOOK, RelayService.callStateToken(offhook))
        assertEquals(TelephonyManager.EXTRA_STATE_IDLE, RelayService.callStateToken(idle))
        assertNull(RelayService.callStateToken(99))
    }

    @Test fun aggregateRingingResolvesToTheRingingSim() {
        assertEquals(2, RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to idle, 2 to ringing), trackedSim = null))
        assertEquals(1, RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_OFFHOOK, mapOf(1 to offhook, 2 to idle), trackedSim = null))
    }

    @Test fun aggregateRingingWithNoOrAmbiguousSimDoesNotGuess() {
        assertNull(RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to idle, 2 to idle), trackedSim = null))
        assertNull(RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_RINGING, emptyMap(), trackedSim = null))
        // Both SIMs ringing: only the tracked call's SIM may be chosen.
        assertNull(RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to ringing, 2 to ringing), trackedSim = null))
        assertEquals(2, RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to ringing, 2 to ringing), trackedSim = 2))
    }

    @Test fun aggregateIdleBelongsToTheTrackedCall() {
        assertEquals(2, RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_IDLE, mapOf(1 to idle, 2 to idle), trackedSim = 2))
        assertEquals(1, RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_IDLE, mapOf(1 to idle), trackedSim = null))
        assertNull(RelayService.resolveAggregateSim(
            TelephonyManager.EXTRA_STATE_IDLE, mapOf(1 to idle, 2 to idle), trackedSim = null))
    }

    @Test fun staleTrackedCallIsReconciledWhenEverySimIsIdle() {
        val states = mapOf(1 to idle, 2 to idle)
        assertTrue(RelayService.isStaleLegacyCall("active", 1, 2,
            TelephonyManager.EXTRA_STATE_RINGING, states, ageMs = 60_000))
        assertTrue(RelayService.isStaleLegacyCall("ringing", 1, 2,
            TelephonyManager.EXTRA_STATE_IDLE, states, ageMs = 60_000))
        // A fresh tracked call is not stale: the idle query may simply lag.
        assertFalse(RelayService.isStaleLegacyCall("ringing", 1, 2,
            TelephonyManager.EXTRA_STATE_IDLE, states, ageMs = 1_000))
        assertFalse(RelayService.isStaleLegacyCall("active", 1, 1,
            TelephonyManager.EXTRA_STATE_IDLE, emptyMap(), ageMs = 60_000))
    }

    @Test fun sameSimRingRepeatIsOnlyStalePastAnyPlausibleRing() {
        val states = mapOf(1 to idle)
        assertFalse(RelayService.isStaleLegacyCall("ringing", 1, 1,
            TelephonyManager.EXTRA_STATE_RINGING, states, ageMs = 30_000))
        assertTrue(RelayService.isStaleLegacyCall("ringing", 1, 1,
            TelephonyManager.EXTRA_STATE_RINGING, states, ageMs = 120_000))
    }

    @Test fun newRingAfterStaleActiveOrRingingCallReconciles() {
        // Tracked active, but no SIM is off-hook and the other SIM rings.
        assertTrue(RelayService.isStaleLegacyCall("active", 1, 2,
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to idle, 2 to ringing), ageMs = 60_000))
        // A live active call (its SIM still off-hook) is call waiting, not stale.
        assertFalse(RelayService.isStaleLegacyCall("active", 1, 2,
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to offhook, 2 to ringing), ageMs = 60_000))
        // Previous ring on SIM 1 ended (missed idle); SIM 2 rings now.
        assertTrue(RelayService.isStaleLegacyCall("ringing", 1, 2,
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to idle, 2 to ringing), ageMs = 3_000))
        // Both still ringing is a second incoming call, not a stale first one.
        assertFalse(RelayService.isStaleLegacyCall("ringing", 1, 2,
            TelephonyManager.EXTRA_STATE_RINGING, mapOf(1 to ringing, 2 to ringing), ageMs = 3_000))
    }
}
