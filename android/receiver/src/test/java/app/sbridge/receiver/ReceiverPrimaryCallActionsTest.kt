package app.sbridge.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverPrimaryCallActionsTest {
    @Test fun incomingActionsStayVisibleWhileTheSenderResponds() {
        val actions = receiverPrimaryCallActions("ringing", canOperateHere = true, canEnd = true,
            pending = false, ending = false)
        assertEquals(listOf(R.string.r_decline, R.string.r_answer), actions.map { it.title })
        assertTrue(actions.all { it.enabled })
        assertEquals(actions.map { it.copy(enabled = false) },
            receiverPrimaryCallActions("ringing", canOperateHere = true, canEnd = true, pending = true, ending = false))
        assertEquals(listOf(R.string.r_answer), receiverPrimaryCallActions("ringing", canOperateHere = true,
            canEnd = false, pending = false, ending = false).map { it.title })
        assertTrue(receiverPrimaryCallActions("ringing", canOperateHere = false, canEnd = false,
            pending = false, ending = false).isEmpty())
    }

    @Test fun dialingCanBeCanceledUntilHangupIsPending() {
        assertEquals(listOf(ReceiverPrimaryCallAction(R.string.r_end_call, true)),
            receiverPrimaryCallActions("dialing", canOperateHere = false, canEnd = true, pending = true, ending = false))
        assertEquals(listOf(ReceiverPrimaryCallAction(R.string.r_end_call, false)),
            receiverPrimaryCallActions("dialing", canOperateHere = false, canEnd = true, pending = true, ending = true))
    }

    @Test fun relayRecoveryCanExposeEndWithoutExposingOtherControls() {
        assertEquals(listOf(ReceiverPrimaryCallAction(R.string.r_end_call, true)),
            receiverPrimaryCallActions("active", canOperateHere = false, canEnd = true, pending = false, ending = false))
        assertTrue(receiverPrimaryCallActions("held", canOperateHere = false, canEnd = false,
            pending = false, ending = false).isEmpty())
    }
}
