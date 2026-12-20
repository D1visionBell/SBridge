package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Test

class CellularCallProgressTest {
    @Test fun distinguishesRingbackFromAnswer() {
        assertEquals(CellularCallProgress.WAITING, parse(3, 0))
        assertEquals(CellularCallProgress.WAITING, parse(4, 0))
        assertEquals(CellularCallProgress.WAITING, parse(4, 1))
        assertEquals(CellularCallProgress.ANSWERED, parse(1, 0))
        assertEquals(CellularCallProgress.ANSWERED, parse(-1, 1))
        assertEquals(CellularCallProgress.WAITING, parse(0, 0))
        assertEquals(CellularCallProgress.UNAVAILABLE, parse(-1, -1))
        assertEquals(CellularCallProgress.UNAVAILABLE, CellularCallProgress.parse(sequenceOf("Permission Denial")))
    }

    private fun parse(vararg states: Int) = CellularCallProgress.parse(
        states.asSequence().map { "    mForegroundCallState=$it" }
    )
}
