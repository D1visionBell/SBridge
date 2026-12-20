package app.sbridge.android

internal const val LEGACY_CALL_HISTORY_LIMIT = 100
internal const val CALL_HISTORY_LIMIT = 500

internal fun callHistoryLimit(request: Any?) = when (request) {
    CALL_HISTORY_LIMIT -> CALL_HISTORY_LIMIT
    else -> LEGACY_CALL_HISTORY_LIMIT
}
