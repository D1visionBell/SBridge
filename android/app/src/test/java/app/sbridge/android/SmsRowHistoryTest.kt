package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsRowHistoryTest {
    private val known = mapOf(1L to "first", 2L to "second")
    @Test fun outOfWindowAndReappearingRowsArePreserved() {
        val first = verifiedSmsAbsence(known, setOf(1L, 3L), 3L, true)
        assertEquals(mapOf(2L to "second"), first)
        assertTrue(verifiedSmsAbsence(first, setOf(2L, 3L), 3L, true).isEmpty())
        assertEquals(first, verifiedSmsAbsence(first, setOf(3L), 3L, true))
    }

    @Test fun noDeletionOnPartialOrUnavailableProviderOrLargeDrop() {
        assertTrue(verifiedSmsAbsence(known, emptySet(), 3L, true).isEmpty())
        assertTrue(verifiedSmsAbsence(known, setOf(1L), 3L, true).isEmpty())
        assertTrue(verifiedSmsAbsence(known, setOf(3L), 3L, false).isEmpty())
        val many = (1L..101L).associateWith { it.toString() }
        assertTrue(verifiedSmsAbsence(many, setOf(102L), 102L, true).isEmpty())
    }
}
