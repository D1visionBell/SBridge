package app.sbridge.android

import android.content.Intent
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarrierCallTest {
    @Test fun aggregateRingingResolvesItsSimFromPerSubscriptionStates() {
        val intent = Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_RINGING)
            .putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, "+12025550123")
        // No subscription extra: the broadcast alone does not name a SIM, but the
        // event is no longer dropped — the ringing SIM is resolved from call states.
        assertNull(RelayService.carrierCallSubscription(intent))
        assertEquals(2, RelayService.resolveAggregateSim(TelephonyManager.EXTRA_STATE_RINGING,
            mapOf(1 to TelephonyManager.CALL_STATE_IDLE, 2 to TelephonyManager.CALL_STATE_RINGING),
            trackedSim = null))
        assertNull(RelayService.resolveAggregateSim(TelephonyManager.EXTRA_STATE_RINGING,
            mapOf(1 to TelephonyManager.CALL_STATE_IDLE, 2 to TelephonyManager.CALL_STATE_IDLE),
            trackedSim = null))
    }

    @Test fun carrierRingingCanIdentifyEitherSimWithoutACallerNumber() {
        val intent = Intent(RelayService.ACTION_SUBSCRIPTION_PHONE_STATE)
            .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_RINGING)
        assertEquals(1, RelayService.carrierCallSubscription(intent.putExtra("subscription", 1)))
        assertEquals(2, RelayService.carrierCallSubscription(intent.putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 2)))
    }
}
