package app.sbridge.receiver

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class CallReminderTest {
    @Test fun rescheduleAndCancelOnlyAffectOneCall() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val a = UUID.randomUUID().toString()
        val b = UUID.randomUUID().toString()
        val time = System.currentTimeMillis() + 3_600_000L
        try {
            CallReminder.schedule(context, a, time)
            CallReminder.schedule(context, b, time)
            CallReminder.schedule(context, a, time + 60_000L)
            assertEquals(time + 60_000L, CallReminder.due(context, a))
            CallReminder.schedule(context, a, 0)
            assertEquals(0L, CallReminder.due(context, a))
            assertEquals(time, CallReminder.due(context, b))
        } finally {
            CallReminder.schedule(context, a, 0)
            CallReminder.schedule(context, b, 0)
        }
    }
}
