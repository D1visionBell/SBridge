package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SenderHardeningTest {
    @Test
    fun scheduledSmsToleratesLateInexactAlarms() {
        val hour = 60 * 60 * 1_000L
        assertTrue(SenderSmsOutbox.sendsLate(hour, exact = true))
        assertFalse(SenderSmsOutbox.sendsLate(hour + 1, exact = true))
        assertTrue(SenderSmsOutbox.sendsLate(5 * hour, exact = false))
        assertTrue(SenderSmsOutbox.sendsLate(6 * hour, exact = false))
        assertFalse(SenderSmsOutbox.sendsLate(6 * hour + 1, exact = false))
    }

    @Test
    fun statusPollSlowsDownWhileTheScreenIsOff() {
        assertEquals(15_000L, RelayService.statusPollDelay(interactive = true))
        assertEquals(60_000L, RelayService.statusPollDelay(interactive = false))
    }

    @Test
    fun malformedRequestIdsAreRejectedWithoutThrowing() {
        assertTrue(RelayService.requestId("123e4567-e89b-12d3-a456-426614174000"))
        assertTrue(RelayService.requestId("123E4567-E89B-12D3-A456-426614174000"))
        for (invalid in listOf("", "not-a-uuid", "123e4567-e89b-12d3-a456-42661417400", "123e4567+e89b-12d3-a456-426614174000",
                "1-1-1-1-1aaaaaaaaaaaaaaaaaaaaaaaaaaa")) {
            assertFalse(invalid, RelayService.requestId(invalid))
        }
    }

    @Test
    fun savedMtuAddressesKeepTheMostRecentOnly() {
        val recent = (1..32).map { "addr$it" }
        val next = recentLinkAddresses(recent, "new", 32)
        assertEquals(32, next.size)
        assertEquals("new", next.first())
        assertFalse("addr32" in next)
        assertEquals(listOf("addr5", "addr1", "addr2"), recentLinkAddresses(listOf("addr1", "addr2", "addr5"), "addr5", 3))
    }

    @Test
    fun unauthenticatedLinksCannotTakeEverySlot() {
        assertTrue(admitsPendingLink(pendingCount = 2, unsubscribedPending = 0, limit = 3))
        assertFalse(admitsPendingLink(pendingCount = 3, unsubscribedPending = 0, limit = 3))
        assertTrue(admitsPendingLink(pendingCount = 3, unsubscribedPending = 1, limit = 3))
        data class Link(val name: String, val subscribed: Boolean)
        val pending = listOf(Link("a", true), Link("b", false), Link("c", false))
        assertEquals("b", pendingLinkToReplace(pending, Link::subscribed, 3)?.name)
        assertNull(pendingLinkToReplace(pending.take(2), Link::subscribed, 3))
        assertNull(pendingLinkToReplace(pending.map { it.copy(subscribed = true) }, Link::subscribed, 3))
    }

    @Test
    fun backgroundTaskRefusesASecondStartAndKeepsItsResult() {
        val posted = CountDownLatch(1)
        lateinit var finish: Runnable
        val task = SenderTask<Int>("test") {
            finish = it
            posted.countDown()
        }
        val release = CountDownLatch(1)
        assertTrue(task.start { release.await(5, TimeUnit.SECONDS); 7 })
        assertTrue(task.running)
        assertFalse(task.start { 8 })
        release.countDown()
        assertTrue(posted.await(5, TimeUnit.SECONDS))
        finish.run()
        assertFalse(task.running)
        assertEquals(7, task.takeOutcome()?.getOrNull())
        assertNull(task.takeOutcome())
    }
}
