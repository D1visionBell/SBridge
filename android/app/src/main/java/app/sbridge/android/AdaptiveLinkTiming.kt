package app.sbridge.android

/** Confined to the relay handler. Keep observations across GATT restarts, never across pairings. */
internal class AdaptiveLinkTiming {
    private class History(var delayMs: Long, var lastLoss: Long) {
        var generation = 0L
        var shortLosses = 0
        var lossesAfterRequest = 0
        var backOffUntil = 0L
    }

    private val history = mutableMapOf<String, History>()

    fun connected(id: String, initialDelayMs: Long, now: Long): Session {
        history.entries.removeAll { now - it.value.lastLoss >= RESET_MS }
        val state = history.getOrPut(id) { History(initialDelayMs, now) }
        val delay = if (now < state.backOffUntil) DEFAULT_MS else state.delayMs
        val generation = ++state.generation
        return Session(delay, now) { lifetime, sinceRequest, failed ->
            // Ignore late losses from replaced sessions for the same receiver.
            if (history[id] !== state || generation != state.generation) return@Session
            val end = now + lifetime
            state.lastLoss = end
            if (lifetime >= RESET_MS) {
                history.remove(id)
            } else if (now >= state.backOffUntil) {
                val nearRequest = delay < DEFAULT_MS && sinceRequest != null && sinceRequest in 0L..2_000L
                state.lossesAfterRequest = if (nearRequest) state.lossesAfterRequest + 1 else 0
                state.shortLosses = if (lifetime < 120_000L) state.shortLosses + 1 else 0
                when {
                    failed || state.lossesAfterRequest >= 2 -> {
                        // Association alone does not establish cause. Stop accelerating for a while.
                        state.backOffUntil = end + BACKOFF_MS
                        state.delayMs = initialDelayMs
                        state.shortLosses = 0
                        state.lossesAfterRequest = 0
                    }
                    nearRequest -> Unit
                    sinceRequest == null && lifetime < delay -> state.delayMs = FAST_MS
                    state.shortLosses >= 2 -> {
                        state.delayMs = if (delay == DEFAULT_MS) 1_500L else FAST_MS
                        state.shortLosses = 0
                    }
                }
            }
        }
    }

    class Session internal constructor(
        val delayMs: Long,
        private val started: Long,
        private val record: (Long, Long?, Boolean) -> Unit
    ) {
        private var attemptedAt: Long? = null
        private var failed = false

        fun requested(now: Long, accepted: Boolean) {
            if (attemptedAt == null) attemptedAt = now
            if (!accepted) failed = true
        }

        fun lost(now: Long) = record(now - started, attemptedAt?.let { now - it }, failed)
    }

    companion object {
        const val DEFAULT_MS = 6_000L
        const val FAST_MS = 400L
        private const val BACKOFF_MS = 5 * 60_000L
        private const val RESET_MS = 10 * 60_000L
    }
}
