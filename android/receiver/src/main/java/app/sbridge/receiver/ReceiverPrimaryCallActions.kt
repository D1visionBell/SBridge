package app.sbridge.receiver

import androidx.annotation.StringRes

internal data class ReceiverPrimaryCallAction(@get:StringRes val title: Int, val enabled: Boolean)

internal fun receiverPrimaryCallActions(
    state: String,
    canOperateHere: Boolean,
    canEnd: Boolean,
    pending: Boolean,
    ending: Boolean,
): List<ReceiverPrimaryCallAction> = buildList {
    val ringing = state == "ringing"
    if (canEnd && (!ringing || canOperateHere)) {
        val title = if (ringing) R.string.r_decline else R.string.r_end_call
        add(ReceiverPrimaryCallAction(title, enabled = !ending && (!pending || state == "dialing")))
    }
    if (ringing && canOperateHere) {
        add(ReceiverPrimaryCallAction(R.string.r_answer, enabled = !pending && !ending))
    }
}
