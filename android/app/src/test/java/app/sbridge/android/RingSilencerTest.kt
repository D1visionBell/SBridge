package app.sbridge.android

import android.app.NotificationManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RingSilencerTest {
    @Test fun onlyAllAndPriorityFiltersAreTightened() {
        assertTrue(RingSilencer.tightensFilter(NotificationManager.INTERRUPTION_FILTER_ALL))
        assertTrue(RingSilencer.tightensFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY))
        // The user's own DND (NONE/ALARMS) must never be undone on restore, and
        // UNKNOWN cannot be restored at all, so neither is ever tightened.
        assertFalse(RingSilencer.tightensFilter(NotificationManager.INTERRUPTION_FILTER_NONE))
        assertFalse(RingSilencer.tightensFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS))
        assertFalse(RingSilencer.tightensFilter(NotificationManager.INTERRUPTION_FILTER_UNKNOWN))
        assertFalse(RingSilencer.tightensFilter(null))
    }
}
