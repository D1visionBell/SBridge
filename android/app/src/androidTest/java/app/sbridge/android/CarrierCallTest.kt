package app.sbridge.android

import android.content.Intent
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarrierCallTest {
    @Test fun aggregateRingingDoesNotIdentifyACarrierCall() {
        val intent = Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_RINGING)
            .putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, "+12025550123")
        assertNull(RelayService.carrierCallSubscription(intent))
    }

    @Test fun carrierRingingCanIdentifyEitherSimWithoutACallerNumber() {
        val intent = Intent(RelayService.ACTION_SUBSCRIPTION_PHONE_STATE)
            .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_RINGING)
        assertEquals(1, RelayService.carrierCallSubscription(intent.putExtra("subscription", 1)))
        assertEquals(2, RelayService.carrierCallSubscription(intent.putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 2)))
    }
}
