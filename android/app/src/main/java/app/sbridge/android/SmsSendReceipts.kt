package app.sbridge.android

import java.util.Locale

internal class SmsSendReceipts {
    data class Receipt(val error: String?, val messageID: String? = null)

    private val results = linkedMapOf<String, Receipt>()

    operator fun get(id: String) = results[id.lowercase(Locale.ROOT)]

    fun record(id: String, error: String?, messageID: String? = null) {
        results[id.lowercase(Locale.ROOT)] = Receipt(error, messageID)
        if (results.size > 64) results.remove(results.keys.first())
    }
}

// GSM TP-Status 0 confirms recipient delivery. Forwarded, pending and unknown are inconclusive.
internal fun deliveryOutcome(format: String, status: Int): Boolean? = when {
    format != "3gpp" -> null
    status == 0 -> true
    status in 0x40..0x7f -> false
    else -> null
}

internal class SmsParts(remaining: Int, failed: Boolean = false) {
    var remaining = remaining
        private set
    var failed = failed
        private set

    fun record(part: Int, succeeded: Boolean): Boolean {
        if (part !in 0..7 || remaining and (1 shl part) == 0) return false
        remaining = remaining xor (1 shl part)
        failed = failed || !succeeded
        return true
    }

    companion object {
        fun waiting(count: Int) = SmsParts((1 shl count) - 1)
    }
}
