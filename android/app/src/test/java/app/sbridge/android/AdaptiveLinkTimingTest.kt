package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveLinkTimingTest {
    private val timing = AdaptiveLinkTiming()
    private fun connect(now: Long, id: String = "a", initial: Long = 6_000L) = timing.connected(id, initial, now)

    @Test fun lateLossFromReplacedSessionDoesNotAccelerateTheNextConnection() {
        val old = connect(0)
        connect(500)
        old.lost(900)
        assertEquals(6_000L, connect(2_000).delayMs)
    }

    @Test fun lossBeforeFirstRequestAdvancesOnlyThatReceiver() {
        connect(0).lost(1_106)
        assertEquals(400L, connect(2_000).delayMs)
        assertEquals(6_000L, connect(2_000, "b").delayMs)
    }

    @Test fun shortConnectionsAccelerateInStepsAndStableConnectionResets() {
        for ((index, delay) in listOf(6_000L, 6_000L, 1_500L, 1_500L, 400L).withIndex()) {
            val now = index * 60_000L
            val session = connect(now)
            assertEquals(delay, session.delayMs)
            session.requested(now + delay, true)
            session.lost(now + if (index == 4) 600_000L else 50_000L)
        }
        assertEquals(6_000L, connect(850_000).delayMs)
    }

    @Test fun repeatedLossJustAfterEarlyPriorityBacksOffEvenOnA17() {
        for (now in listOf(0L, 3_000L)) {
            val session = connect(now, initial = 400L)
            assertEquals(400L, session.delayMs)
            session.requested(now + 440, true)
            session.lost(now + 1_500)
        }
        connect(6_000, initial = 400L).also {
            assertEquals(6_000L, it.delayMs)
            it.lost(7_000)
        }
        assertEquals(400L, connect(305_000, initial = 400L).delayMs)
    }

    @Test fun rejectedEarlyRequestBacksOffEvenIfRetrySucceeded() {
        connect(0).lost(1_478)
        val session = connect(3_000)
        session.requested(3_460, false)
        session.requested(9_460, true)
        session.lost(20_000)
        assertEquals(6_000L, connect(21_000).delayMs)
    }

    @Test fun longAbsenceAndIntentionalStopsDoNotCountAsRepeatedFailures() {
        connect(0).lost(1_100)
        assertEquals(6_000L, connect(602_000).delayMs)
        connect(603_000).lost(620_000)
        assertEquals(6_000L, connect(630_000).delayMs)
    }
}
