package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderContactsTest {
    @Test fun normalizesPersianDigitsAndInternationalPrefixesWithoutDialingCommands() {
        assertEquals("+989121234567", contactNumberKey("۰۰۹۸ (۹۱۲) ۱۲۳-۴۵۶۷"))
        assertEquals("+989121234567", contactNumberKey("+98 912 123 4567"))
        assertNull(contactNumberKey("*#123#"))
        assertNull(contactNumberKey("09;123"))
    }

    @Test fun retainsExistingSharedNumbersAndRejectsNewCollisions() {
        val current = setOf("+1234567890")
        val occupied = current + "+9876543210"
        assertFalse(hasContactNumberConflict(current.toList(), current, occupied))
        assertTrue(hasContactNumberConflict(listOf("+9876543210"), current, occupied))
        assertTrue(hasContactNumberConflict(listOf("+1234567890", "+1234567890"), current, occupied))
        assertFalse(hasContactNumberConflict(listOf("+2345678901"), current, occupied))
    }
}
