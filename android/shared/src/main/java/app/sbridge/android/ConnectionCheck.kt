package app.sbridge.android

import android.app.ActivityManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class LinkStage(val label: String) {
    PREREQUISITES("sb_link_check_ready"), DISCOVERY("sb_link_check_discovery"),
    GATT("sb_link_check_gatt"), SERVICES("sb_link_check_services"),
    AUTHENTICATION("sb_link_check_auth"), ROUND_TRIP("sb_link_check_round_trip")
}

internal enum class LinkIssue(val label: String) {
    BLUETOOTH_OFF("sb_link_check_bluetooth_off"), PERMISSION_DENIED("sb_link_check_permission"),
    NOT_PAIRED("sb_link_check_not_paired"), PAUSED("sb_link_check_paused"),
    RELAY_OFF("sb_link_check_relay_off"), LOCATION_OFF("sb_link_check_location"),
    SCAN_FAILED("sb_link_check_scan_failed"), GATT_FAILED("sb_link_check_gatt_failed"),
    SERVICES_FAILED("sb_link_check_services_failed"), AUTH_FAILED("sb_link_check_auth_failed"),
    LINK_LOST("sb_link_check_link_lost"), TIMEOUT("sb_link_check_timeout"),
    SEND_FAILED("sb_link_check_send_failed")
}

internal data class LinkSignal(val stage: LinkStage, val issue: LinkIssue? = null, val status: Int? = null)

internal fun LinkSignal.recoveryHint(restricted: Boolean): String? = when (issue) {
    LinkIssue.PERMISSION_DENIED -> "sb_link_check_allow"
    LinkIssue.AUTH_FAILED, LinkIssue.NOT_PAIRED -> "sb_link_check_pair"
    LinkIssue.TIMEOUT, LinkIssue.LINK_LOST, LinkIssue.SCAN_FAILED, LinkIssue.SEND_FAILED,
    LinkIssue.GATT_FAILED, LinkIssue.SERVICES_FAILED -> when {
        restricted -> "sb_link_check_restricted"
        stage == LinkStage.ROUND_TRIP -> "sb_link_check_reply"
        else -> "sb_link_check_near"
    }
    else -> null
}

internal data class LinkAttempt(val signal: LinkSignal, val elapsedMs: Long, val milestones: List<LinkStage>,
                                val id: String, val timeline: List<JSONObject>, val responder: Boolean = false,
                                val delivery: JSONObject? = null) {
    fun json() = JSONObject().put("stage", signal.stage.name.lowercase()).put("elapsed_ms", elapsedMs)
        .put("milestones", JSONArray(milestones.map { it.name.lowercase() }))
        .put("error", signal.issue?.name?.lowercase()).put("status", signal.status)
        .put("attempt_id", id).put("observation", if (responder) "responder" else "initiator")
        .put("timeline", JSONArray(timeline))
        .put("pong_delivery", delivery?.takeIf { it.length() > 0 })
}

internal object ConnectionCheck {
    const val PONG_LOG_TAG = "SBridgePong"
    private val handler = Handler(Looper.getMainLooper())
    private var send: ((String) -> Boolean)? = null
    private var retryPing = false
    private var authenticatedOnly: (() -> Boolean)? = null
    private var reconnect: (() -> Unit)? = null
    private var changed: (() -> Unit)? = null
    private var request: String? = null
    private var sentAt = 0L
    private var responseMs: Long? = null
    private var resent = false
    private var profile: JSONObject? = null
    private var context: Context? = null
    private var reportContext: Context? = null
    private var serviceRunning: (() -> Boolean)? = null
    private var attemptId = ""
    private var started = 0L
    private var last = LinkSignal(LinkStage.DISCOVERY)
    private var failure: LinkSignal? = null
    private val milestones = linkedSetOf<LinkStage>()
    private val timeline = mutableListOf<JSONObject>()
    private val results = mutableListOf<LinkAttempt>()
    private var peerProfile: JSONObject? = null
    private val peerResults = mutableListOf<LinkAttempt>()
    private val pongDelivery = mutableMapOf<String, JSONObject>()
    private var reportGeneration = 0
    val running get() = send != null
    val pendingRequestId get() = request
    val stage get() = if (request != null) LinkStage.ROUND_TRIP else last.stage

    fun reset(context: Context? = reportContext) {
        reportGeneration++
        handler.removeCallbacks(poll)
        clearPending()
        last = LinkSignal(LinkStage.DISCOVERY)
        failure = null
        milestones.clear()
        timeline.clear()
        results.clear()
        peerResults.clear()
        pongDelivery.clear()
        profile = null
        peerProfile = null
        context?.getSharedPreferences("connection_tests", Context.MODE_PRIVATE)?.edit()?.clear()?.apply()
        reportContext = null
    }

    fun start(context: Context, role: String, nearby: Boolean, blocked: LinkIssue?,
              ping: (String) -> Boolean, reconnect: () -> Unit,
              authenticatedOnly: (() -> Boolean)? = null, retryPing: Boolean = false,
              serviceRunning: () -> Boolean, changed: () -> Unit) {
        if (running) return
        results.clear()
        this.context = context.applicationContext
        reportContext = context.applicationContext
        this.serviceRunning = serviceRunning
        profile = profile(context, role, nearby, serviceRunning())
        this.changed = changed
        send = ping
        this.retryPing = retryPing
        this.authenticatedOnly = authenticatedOnly
        this.reconnect = reconnect
        begin(if (blocked == null) last.stage else LinkStage.PREREQUISITES)
        if (blocked != null) finish(LinkSignal(LinkStage.PREREQUISITES, blocked), retry = false) else poll.run()
    }

    fun signal(stage: LinkStage, issue: LinkIssue? = null, status: Int? = null) {
        val signal = LinkSignal(stage, issue, status?.takeIf { it in 0..65_535 })
        val updated = signal != last
        last = signal
        if (!running) return
        milestones += stage
        if (updated) record(stage.name.lowercase(), signal)
        if (issue == null && (failure?.stage?.ordinal ?: stage.ordinal) < stage.ordinal) failure = null
        if (issue != null) failure = last
        if (updated) changed?.invoke()
    }

    fun reply(id: String) {
        val expected = request
        if (expected != id) {
            val reason = if (expected == null) "no_pending_request" else "request_id_mismatch"
            Log.i(PONG_LOG_TAG, "attempt=$id pong_rejected reason=$reason expected=$expected")
            return
        }
        responseMs = elapsed(sentAt)
        Log.i(PONG_LOG_TAG, "attempt=$id pong_accepted rtt_ms=$responseMs")
        record("pong_received")
        finish(LinkSignal(LinkStage.ROUND_TRIP), retry = false)
    }

    fun receivedPong(id: String, rejected: Boolean = false) {
        if (request == id.lowercase()) record(if (rejected) "pong_rejected" else "pong_decoded")
    }

    fun pongSubmitted(id: String, status: Int) {
        val delivery = pongDelivery[id.lowercase()] ?: return
        delivery.put("submit_status", status.takeIf { it in 0..65_535 })
            .put("submitted", status == 0 || delivery.optBoolean("submitted"))
    }

    fun pongCallback(id: String, status: Int, final: Boolean) {
        pongDelivery[id.lowercase()]?.put("callback", true)
            ?.put("callback_status", status.takeIf { it in 0..65_535 })?.put("complete", final && status == 0)
        if (final || status != 0) saveReport()
    }

    fun pongInterrupted(id: String, timeout: Boolean = false) {
        val delivery = pongDelivery[id.lowercase()] ?: return
        delivery.put(if (timeout) "timed_out" else "abandoned", true)
        saveReport()
    }

    fun respond(context: Context, role: String, nearby: Boolean, serviceRunning: Boolean, id: String,
                diagnostic: Boolean, queuePong: () -> Boolean): Boolean {
        val received = SystemClock.elapsedRealtime()
        val generation = reportGeneration
        val reportId = id.lowercase()
        val delivery = if (diagnostic && DiagnosticReportWire.validId(reportId)) JSONObject().also {
            pongDelivery[reportId] = it
        } else null
        val queued = queuePong()
        if (generation != reportGeneration) return queued
        if (delivery != null) {
            peerProfile = runCatching { profile(context, role, nearby, serviceRunning) }.getOrNull()
            if (peerProfile == null) {
                pongDelivery.remove(reportId)
                return queued
            }
            reportContext = context.applicationContext
            val error = if (queued) null else LinkIssue.SEND_FAILED
            val took = elapsed(received)
            val steps = listOf(step("ping_received", 0, context, serviceRunning),
                step(if (queued) "pong_queued" else "round_trip", took, context, serviceRunning,
                    LinkSignal(LinkStage.ROUND_TRIP, error)))
            peerResults.removeAll { it.id == reportId }
            if (peerResults.size == 2) pongDelivery.remove(peerResults.removeAt(0).id)
            peerResults += LinkAttempt(LinkSignal(LinkStage.ROUND_TRIP, error), took,
                listOf(LinkStage.ROUND_TRIP), reportId, steps, responder = true, delivery = delivery)
            saveReport()
        }
        return queued
    }

    fun detail(context: Context): String? {
        if (running) {
            val label = if (results.isEmpty()) "sb_link_check_testing" else "sb_link_check_retrying"
            return context.linkCheckText(label, context.linkCheckText(stage.label))
        }
        val signal = results.lastOrNull()?.signal ?: return null
        val issue = signal.issue
        if (issue == null) {
            // The round trip is the user-facing measurement. Keep setup and retry timing in the report.
            val ms = responseMs ?: return context.linkCheckText("sb_test_passed")
            return context.linkCheckText(if (resent) "sb_link_check_resent" else "sb_link_check_rtt", ms)
        }
        // Keep only the current failure and its next action on screen, even after multiple attempts.
        val failure = if (issue == LinkIssue.TIMEOUT && signal.stage == LinkStage.ROUND_TRIP)
            "sb_link_check_no_reply" else issue.label
        val hint = signal.recoveryHint(profile?.optBoolean("background_restricted") == true)
        return listOfNotNull(context.linkCheckText(failure), hint?.let { context.linkCheckText(it) })
            .joinToString("\n")
    }

    fun report(): JSONObject? {
        if (running) return null
        val attempts = results.filter { it.signal.issue != null || it.signal.stage == LinkStage.ROUND_TRIP }
        if (attempts.isEmpty() && peerResults.isEmpty()) return null
        return JSONObject().put("schema", 2).put("test", if (attempts.isEmpty()) peerProfile else profile)
            .put("attempts", JSONArray(attempts.map(LinkAttempt::json)))
            .apply { if (peerResults.isNotEmpty()) put("peer_attempts", JSONArray(peerResults.map(LinkAttempt::json))) }
    }

    fun receiverReport(context: Context, nearby: Boolean, running: Boolean, probes: JSONArray): JSONObject {
        return (latestReport(context) ?: JSONObject().put("schema", 2)
            .put("test", profile(context, "android_receiver", nearby, running)).put("attempts", JSONArray()))
            .put("audio_probes", probes)
    }

    fun latestReport(context: Context): JSONObject? {
        val current = report()
        val prefs = context.getSharedPreferences("connection_tests", Context.MODE_PRIVATE)
        val saved = runCatching { JSONObject(prefs.getString("latest", null) ?: return current) }.getOrNull()
            ?.takeIf { prefs.getString("build", null) == Build.FINGERPRINT } ?: return current
        val latest = current ?: return saved
        for (key in listOf("attempts", "peer_attempts")) {
            if ((latest.optJSONArray(key)?.length() ?: 0) == 0) {
                saved.optJSONArray(key)?.let { latest.put(key, it) }
            }
        }
        return latest
    }

    private fun saveReport() {
        val app = reportContext ?: return
        if (running) return
        val report = latestReport(app) ?: return
        app.getSharedPreferences("connection_tests", Context.MODE_PRIVATE).edit()
            .putString("build", Build.FINGERPRINT).putString("latest", report.toString()).apply()
    }

    private val poll = object : Runnable {
        override fun run() {
            val ping = send ?: return
            if (request == null) {
                if (authenticatedOnly?.invoke() == true) {
                    finish(LinkSignal(LinkStage.AUTHENTICATION), retry = false)
                    return
                }
                val id = attemptId
                if (runCatching { ping(id) }.getOrElse {
                        signal(LinkStage.ROUND_TRIP, LinkIssue.SEND_FAILED)
                        false
                    }) {
                    request = id
                    sentAt = SystemClock.elapsedRealtime()
                    failure = null
                    milestones += LinkStage.ROUND_TRIP
                    record("ping_sent")
                    Log.i(PONG_LOG_TAG, "attempt=$id ping_queued")
                    changed?.invoke()
                }
            }
            val waitSince = if (request == null) started else sentAt
            val waitFor = if (request == null) 16_000 else 6_000
            val waiting = SystemClock.elapsedRealtime() - waitSince
            if (waiting >= waitFor) {
                val timeout = failure ?: LinkSignal(stage, LinkIssue.TIMEOUT)
                finish(timeout, retry = results.isEmpty())
            } else {
                val id = request
                if (retryPing && id != null && waiting >= 3_000 && failure == null) {
                    retryPing = false
                    if (runCatching { ping(id) }.getOrDefault(false)) {
                        resent = true
                        record("ping_sent")
                        Log.i(PONG_LOG_TAG, "attempt=$id ping_retry_queued")
                    }
                }
                handler.postDelayed(this, 250)
            }
        }
    }

    private fun begin(initialStage: LinkStage = last.stage) {
        responseMs = null
        resent = false
        started = SystemClock.elapsedRealtime()
        attemptId = UUID.randomUUID().toString()
        timeline.clear()
        milestones.clear()
        milestones += initialStage
        record(initialStage.name.lowercase())
        failure = null
        request = null
        changed?.invoke()
    }

    private fun finish(result: LinkSignal, retry: Boolean) {
        handler.removeCallbacks(poll)
        if (result.issue != null || timeline.lastOrNull()?.optString("step") != "pong_received") {
            record(result.stage.name.lowercase(), result)
        }
        val issue = result.issue
        if (request != null && issue != null) {
            Log.i(PONG_LOG_TAG, "attempt=$attemptId test_failed issue=${issue.name.lowercase()} status=${result.status} wait_ms=${elapsed(sentAt)}")
        }
        results += LinkAttempt(result, elapsed(started), (milestones + result.stage).toList(), attemptId, timeline.toList())
        request = null
        if (retry) {
            begin()
            runCatching { reconnect?.invoke() }
            handler.post(poll)
        } else {
            val listener = changed
            clearPending()
            saveReport()
            listener?.invoke()
        }
    }

    private fun clearPending() {
        request = null
        send = null
        retryPing = false
        authenticatedOnly = null
        reconnect = null
        serviceRunning = null
        context = null
        changed = null
    }

    private fun elapsed(since: Long) = (SystemClock.elapsedRealtime() - since).coerceIn(0, 120_000)

    private fun record(name: String, signal: LinkSignal? = null) {
        val app = context ?: return
        // Keep the first stages and the most recent outcomes on noisy links.
        if (timeline.size == 24) timeline.removeAt(12)
        timeline += step(name, elapsed(started), app, serviceRunning?.invoke(), signal)
    }

    private fun step(name: String, elapsed: Long, context: Context, running: Boolean?, signal: LinkSignal? = null) =
        JSONObject().put("step", name).put("elapsed_ms", elapsed)
            .put("screen_on", context.getSystemService(PowerManager::class.java).isInteractive)
            .put("service_running", running).put("error", signal?.issue?.name?.lowercase()).put("status", signal?.status)

    private fun profile(context: Context, role: String, nearby: Boolean, running: Boolean): JSONObject {
        val power = context.getSystemService(PowerManager::class.java)
        val activity = context.getSystemService(ActivityManager::class.java)
        val bluetooth = context.getSystemService(BluetoothManager::class.java).adapter
        val app = context.packageManager.getPackageInfo(context.packageName, 0)
        return JSONObject().put("role", role).put("model", Build.MODEL).put("os", Build.VERSION.RELEASE)
            .put("app", app.versionName).put("app_build", androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(app).toString())
            .put("firmware", Build.VERSION.INCREMENTAL).put("screen_on", power.isInteractive).put("service_running", running)
            .put("bluetooth_on", runCatching { bluetooth?.isEnabled }.getOrNull())
            .put("nearby_permission", nearby).put("power_save", power.isPowerSaveMode)
            .put("battery_optimized", !power.isIgnoringBatteryOptimizations(context.packageName))
            .put("background_restricted", if (Build.VERSION.SDK_INT >= 28) activity.isBackgroundRestricted else null)
    }
}

private fun Context.linkCheckText(name: String, vararg args: Any) =
    getString(resources.getIdentifier(name, "string", packageName), *args)

