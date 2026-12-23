package app.sbridge.android

/** One bounded preflight per Sender. Never use a reply from a different link, even for the same phone. */
internal class PezhvakDoctor(val receiver: String, val id: String, val remote: ReceiverLink?, val start: Long) {
    var pending: ReceiverLink? = null
    var verified: ReceiverLink? = null
        private set
    var mic = false
        private set
    var restricted = false
        private set
    var alerts = true
        private set
    var pingAt = -1L
    var retried = false
    var preparingAt = -1L
    var restartedAt = -1L
    var reconnected = false
    var searched = false

    fun receive(link: ReceiverLink, request: String, mic: Boolean, restricted: Boolean, alerts: Boolean): Boolean {
        if (link !== pending || link.id != receiver || request != id || link === verified) return false
        verified = link
        this.mic = mic
        this.restricted = restricted
        this.alerts = alerts
        return true
    }

    fun result(issue: Pezhvak?, power: Boolean, notifications: Boolean): List<Pezhvak> = buildList {
        add(issue ?: when {
            verified == null -> Pezhvak.OFFLINE
            !mic -> Pezhvak.MIC
            reconnected || restartedAt >= 0 || preparingAt >= 0 || searched -> Pezhvak.REPAIRED
            else -> Pezhvak.READY
        })
        if (power) add(Pezhvak.POWER)
        if (!notifications) add(Pezhvak.SENDER_ALERTS)
        if (verified != null && restricted) add(Pezhvak.RECEIVER_POWER)
        if (verified != null && !alerts) add(Pezhvak.ALERTS)
    }
}
