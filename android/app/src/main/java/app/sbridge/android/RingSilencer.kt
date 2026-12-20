package app.sbridge.android

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.TelecomManager
import android.util.Log

/**
 * Silences this phone's ringtone for one ringing SIM call, after a linked Receiver has
 * confirmed it is presenting the call, and restores the previous settings when ringing ends.
 *
 * TelecomManager.silenceRinger() alone is not enough on Samsung: One UI can keep playing
 * the ringtone from its own in-call UI (and silenceRinger is unavailable when SBridge is
 * not the default dialer), so this layers, in order:
 *  1. Telecom silenceRinger() (per-call, nothing to restore),
 *  2. Do Not Disturb interruption filter, only when the user already granted
 *     notification-policy access (never prompts for it),
 *  3. ring/notification stream volumes to zero (plus mute) and ringer mode to vibrate.
 * Layers 2-3 are refused or silently ignored by Android without notification-policy
 * access, so every layer is verified after setting it and only verified changes are
 * recorded for restore; the settings UI asks for that access when the option is on.
 * Every changed value is saved first and restored only if it still holds the value set
 * here, so a volume/mode the user changes while ringing is never overridden on restore,
 * and a phone the user had already silenced (vibrate/silent/DND/muted) is left as found.
 * The saved state is persisted (commit) before applying, so if the process is killed
 * mid-ring, [restoreStale] on the next start puts the ringer settings back instead of
 * leaving the phone silent forever.
 * Dual-SIM needs no special case: the ringtone always plays on the ring stream, whichever
 * subscription is ringing; [stillRinging] decides when to restore.
 */
internal object RingSilencer {
    private const val TAG = "SBridgeRing"
    private const val PREFS = "ring_silencer"
    private const val POLL_MS = 400L
    // Samsung can restart the ringtone shortly after it starts; re-apply briefly, then
    // only watch for the end so a deliberate volume-up by the user is respected.
    private const val REAPPLY_MS = 2_000L
    private const val MAX_MS = 180_000L
    private const val NO_FILTER = Int.MIN_VALUE
    private const val NO_MODE = Int.MIN_VALUE

    // Lazy so pure-logic unit tests can load this object without an Android runtime.
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    private class Saved(
        val ringerMode: Int,
        val ringVolume: Int,
        val notificationVolume: Int,
        val ringMuted: Boolean,
        val notificationMuted: Boolean,
        val interruptionFilter: Int?,
        var appliedFilter: Boolean = false,
        // The ringer mode our layers left behind, if it differs from the user's own.
        // Muting the ring stream can itself flip NORMAL to vibrate/silent, so this is
        // read back after applying rather than assumed to be VIBRATE.
        var appliedMode: Int? = null
    )

    private var saved: Saved? = null
    private var stillRinging: (() -> Boolean)? = null
    private var startedAt = 0L
    private var appContext: Context? = null

    private val poll = object : Runnable {
        override fun run() = synchronized(RingSilencer) {
            val context = appContext ?: return@synchronized
            val ringing = runCatching { stillRinging?.invoke() ?: false }.getOrDefault(false)
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (!ringing || elapsed >= MAX_MS) {
                restore(context)
                return@synchronized
            }
            if (elapsed < REAPPLY_MS) { apply(context); persist(context) }
            handler.postDelayed(this, POLL_MS)
        }
    }

    /** Returns true when at least one silencing layer verifiably took effect. */
    @Synchronized fun silence(context: Context, stillRinging: () -> Boolean): Boolean {
        val app = context.applicationContext
        appContext = app
        this.stillRinging = stillRinging
        if (saved == null) {
            // A previous process may have died mid-ring; put its settings back before
            // saving fresh ones, or the already-silenced values become the "originals".
            restoreStale(app)
            val audio = app.getSystemService(AudioManager::class.java)
            val notifications = app.getSystemService(NotificationManager::class.java)
            saved = Saved(
                ringerMode = runCatching { audio.ringerMode }.getOrDefault(AudioManager.RINGER_MODE_NORMAL),
                ringVolume = runCatching { audio.getStreamVolume(AudioManager.STREAM_RING) }.getOrDefault(0),
                notificationVolume = runCatching {
                    audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
                }.getOrDefault(0),
                ringMuted = runCatching { audio.isStreamMute(AudioManager.STREAM_RING) }.getOrDefault(false),
                notificationMuted = runCatching {
                    audio.isStreamMute(AudioManager.STREAM_NOTIFICATION)
                }.getOrDefault(false),
                interruptionFilter = runCatching {
                    notifications.currentInterruptionFilter.takeIf {
                        notifications.isNotificationPolicyAccessGranted
                    }
                }.getOrNull()
            )
            startedAt = SystemClock.elapsedRealtime()
            persist(app)
        }
        val applied = apply(app)
        persist(app)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, POLL_MS)
        Log.i(TAG, "Ring silencing applied=$applied")
        return applied
    }

    // silenceRinger needs MODIFY_PHONE_STATE or the default-dialer role; the call is
    // wrapped in runCatching and the volume/DND layers below cover the no-role case.
    @SuppressLint("MissingPermission")
    private fun apply(context: Context): Boolean {
        val state = saved ?: return false
        var applied = false
        if (runCatching { context.getSystemService(TelecomManager::class.java).silenceRinger() }.isSuccess) {
            applied = true
        }
        val notifications = context.getSystemService(NotificationManager::class.java)
        // Only ALL/PRIORITY are ours to tighten. NONE/ALARMS are already at least as
        // quiet (the user's own DND: never undo it), and UNKNOWN cannot be restored.
        if (tightensFilter(state.interruptionFilter)) {
            runCatching {
                notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
            }
            if (runCatching { notifications.currentInterruptionFilter }.getOrNull() ==
                NotificationManager.INTERRUPTION_FILTER_ALARMS
            ) {
                state.appliedFilter = true
                applied = true
            }
        }
        val audio = context.getSystemService(AudioManager::class.java)
        for (stream in intArrayOf(AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION)) {
            runCatching { audio.setStreamVolume(stream, 0, 0) }
            runCatching { audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0) }
            // Without notification-policy access Android may clamp ring volume above
            // zero or ignore the mute; only count the layer if it actually silenced.
            if (runCatching { audio.getStreamVolume(stream) }.getOrDefault(-1) == 0 ||
                runCatching { audio.isStreamMute(stream) }.getOrDefault(false)
            ) applied = true
        }
        if (state.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            runCatching { audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE }
        }
        val modeNow = runCatching { audio.ringerMode }.getOrNull()
        if (modeNow != null && modeNow != state.ringerMode) {
            state.appliedMode = modeNow
            applied = true
        }
        return applied
    }

    /** Restores whatever [silence] changed. Safe to call when nothing is silenced. */
    @Synchronized fun restore(context: Context) {
        handler.removeCallbacks(poll)
        stillRinging = null
        val state = saved ?: return
        saved = null
        restoreSaved(context.applicationContext, state)
    }

    /**
     * Puts back ringer settings a previous process saved before being killed mid-ring.
     * No-op while this process is actively silencing, or when nothing was persisted.
     */
    @Synchronized fun restoreStale(context: Context) {
        if (saved != null) return
        val app = context.applicationContext
        val state = loadPersisted(app) ?: return
        Log.i(TAG, "Restoring ring settings left by a previous process")
        restoreSaved(app, state)
    }

    private fun restoreSaved(app: Context, state: Saved) {
        clearPersisted(app)
        val audio = app.getSystemService(AudioManager::class.java)
        val notifications = app.getSystemService(NotificationManager::class.java)
        if (state.appliedFilter && state.interruptionFilter != null &&
            runCatching { notifications.currentInterruptionFilter }.getOrNull() ==
            NotificationManager.INTERRUPTION_FILTER_ALARMS
        ) {
            runCatching { notifications.setInterruptionFilter(state.interruptionFilter) }
        }
        // Ringer mode before stream volumes: setting the mode can itself move the ring
        // volume on some OEM builds, Samsung included, so volumes must be written last.
        val appliedMode = state.appliedMode
        if (appliedMode != null &&
            runCatching { audio.ringerMode }.getOrNull() == appliedMode
        ) {
            runCatching { audio.ringerMode = state.ringerMode }
        }
        val modeBeforeStreams = runCatching { audio.ringerMode }.getOrNull()
        for ((stream, volume, mutedBefore) in listOf(
            Triple(AudioManager.STREAM_RING, state.ringVolume, state.ringMuted),
            Triple(AudioManager.STREAM_NOTIFICATION, state.notificationVolume, state.notificationMuted)
        )) {
            // Only unmute a stream we muted; one the user had muted stays muted.
            if (!mutedBefore && runCatching { audio.isStreamMute(stream) }.getOrDefault(false)) {
                runCatching { audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
            }
            if (volume > 0 && runCatching { audio.getStreamVolume(stream) }.getOrDefault(-1) == 0) {
                runCatching { audio.setStreamVolume(stream, volume, 0) }
            }
        }
        // Unmuting the ring stream can flip vibrate/silent back to normal. If the mode
        // was exactly as the user left it before the stream restore and our unmute
        // changed it, put the user's mode back; a mode the user changed mid-ring
        // (modeBeforeStreams != saved) is never touched.
        val modeAfterStreams = runCatching { audio.ringerMode }.getOrNull()
        if (modeBeforeStreams == state.ringerMode && modeAfterStreams != null &&
            modeAfterStreams != state.ringerMode
        ) {
            runCatching { audio.ringerMode = state.ringerMode }
        }
        Log.i(TAG, "Ring silencing restored")
    }

    private fun persist(context: Context) {
        val state = saved ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("ringer_mode", state.ringerMode)
            .putInt("ring_volume", state.ringVolume)
            .putInt("notification_volume", state.notificationVolume)
            .putBoolean("ring_muted", state.ringMuted)
            .putBoolean("notification_muted", state.notificationMuted)
            .putInt("interruption_filter", state.interruptionFilter ?: NO_FILTER)
            .putBoolean("applied_filter", state.appliedFilter)
            .putInt("applied_mode", state.appliedMode ?: NO_MODE)
            .commit()
    }

    private fun loadPersisted(context: Context): Saved? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("ringer_mode")) return null
        return Saved(
            ringerMode = prefs.getInt("ringer_mode", AudioManager.RINGER_MODE_NORMAL),
            ringVolume = prefs.getInt("ring_volume", 0),
            notificationVolume = prefs.getInt("notification_volume", 0),
            ringMuted = prefs.getBoolean("ring_muted", false),
            notificationMuted = prefs.getBoolean("notification_muted", false),
            interruptionFilter = prefs.getInt("interruption_filter", NO_FILTER)
                .takeUnless { it == NO_FILTER },
            appliedFilter = prefs.getBoolean("applied_filter", false),
            appliedMode = prefs.getInt("applied_mode", NO_MODE).takeUnless { it == NO_MODE }
        )
    }

    private fun clearPersisted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    val active get() = saved != null

    /** Only ALL/PRIORITY may be tightened to ALARMS; NONE/ALARMS/UNKNOWN are left alone. */
    internal fun tightensFilter(filter: Int?) =
        filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
            filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
}
