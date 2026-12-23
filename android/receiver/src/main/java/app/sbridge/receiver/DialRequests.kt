package app.sbridge.receiver

import java.util.UUID

/** An exported launcher can consume only a request issued inside this process. */
internal class DialRequests {
    private var pending: Triple<String, String, String?>? = null

    @Synchronized
    fun offer(number: String, contact: String?): String {
        val token = UUID.randomUUID().toString()
        pending = Triple(token, number, contact?.take(256))
        return token
    }

    @Synchronized
    fun take(token: String?): Pair<String, String?>? {
        val entry = pending?.takeIf { it.first == token } ?: return null
        pending = null
        return entry.second to entry.third
    }
}
