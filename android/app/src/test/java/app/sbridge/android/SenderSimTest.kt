package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderSimTest {
    @Test fun oneMappedAccountIsNotTheDefaultWhenTwoLinesAreActive() {
        val routes = SimRoutes(listOf(SimLine(1, "Work", true), SimLine(2, "Personal", false)), null, 2, null)
        assertNull(routes.default(calls = true))
        assertEquals(2, routes.default(calls = false))
        assertFalse(routes.requiresCallSelection)
        assertEquals(1, routes.copy(lines = routes.lines.take(1)).default(calls = true))
        assertEquals(1, routes.copy(configured = 1).default(calls = true))
    }

    @Test fun senderCanDistinguishAndroidDefaultFromAnExplicitChoiceRequirement() {
        val routes = SimRoutes(listOf(SimLine(1, "Work", true), SimLine(2, "Personal", true)), null, null, null)
        assertTrue(routes.requiresCallSelection)
        assertTrue(routes.copy(callSelectionRequired = true).requiresCallSelection)
        assertFalse(routes.copy(callSelectionRequired = false).requiresCallSelection)
        assertFalse(routes.copy(callDefault = 2).requiresCallSelection)
    }

    @Test fun legacyCallAccountsRequireAnUnambiguousNumber() {
        val lines = listOf(1 to "+15550100001", 2 to "+15550100002", 3 to "", 4 to "+15550100002")
        val accounts = listOf("+15550100002" to "shared", "+15550100001" to "work", "" to "unknown")
        assertEquals(listOf(1 to "work"), matchLegacySimAccounts(lines, accounts))
        assertEquals(emptyList<Pair<Int, String>>(),
            matchLegacySimAccounts(lines, accounts + ("+15550100001" to "another account")))
    }
}
