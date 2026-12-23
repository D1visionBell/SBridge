package app.sbridge.receiver

import org.junit.Assert.*
import org.junit.Test

class DialRequestsTest {
    @Test fun requiresTheLatestInternalTokenAndConsumesItOnce() {
        val queue = DialRequests()
        val stale = queue.offer("123", null)
        val current = queue.offer("456", "test")
        assertNull(queue.take(null))
        assertNull(queue.take("external"))
        assertNull(queue.take(stale))
        assertEquals("456" to "test", queue.take(current))
        assertNull(queue.take(current))
    }
}
