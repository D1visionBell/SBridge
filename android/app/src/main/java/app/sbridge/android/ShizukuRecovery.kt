package app.sbridge.android

import app.sbridge.android.AudioSetupDiagnostics.ShizukuIssue

/** A lost helper socket or a transient startup failure can recover while Shizuku is still alive. */
internal class ShizukuRecovery {
    private var windowStart = -1L
    private var attempts = 0

    fun nextDelay(now: Long, issue: ShizukuIssue?): Long? {
        when (issue) {
            null, ShizukuIssue.BIND_TIMEOUT, ShizukuIssue.COMPONENT_NOT_READY, ShizukuIssue.LAUNCH_FAILED -> Unit
            else -> return null
        }
        if (windowStart < 0 || now - windowStart >= 60_000) {
            windowStart = now
            attempts = 0
        }
        return when (attempts) {
            0 -> 2_000L
            1 -> 8_000L
            else -> return null
        }.also { attempts++ }
    }
}
