package app.sbridge.android

import org.json.JSONArray
import org.json.JSONObject

internal object DiagnosticReportWire {
    const val REQUEST = "diagnostic_request"
    const val REPLY = "diagnostic_report"
    const val AUDIO_PROBE = "audio_probe"
    private val idPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    fun validId(id: String) = idPattern.matches(id)

    /** [receiverReport] plus why it was rejected: "ok", "invalid" or "too_large". */
    fun receiverReportChecked(body: JSONObject, expectedRole: String): Pair<JSONObject?, String> {
        val report = receiverReport(body, expectedRole)
        return report to when {
            report != null -> "ok"
            // A structurally valid report that only failed the size cap: rebuild the
            // check by seeing whether the profile itself was acceptable.
            body.optJSONObject("test")?.let {
                it.optString("role") == expectedRole && validText(it.opt("model")) && validText(it.opt("os"))
            } == true -> "too_large"
            else -> "invalid"
        }
    }

    fun receiverReport(body: JSONObject, expectedRole: String): JSONObject? {
        val profile = body.optJSONObject("test") ?: return null
        if (profile.optString("role") != expectedRole || expectedRole !in setOf("android_receiver", "iphone_receiver") ||
            !validText(profile.opt("model")) || !validText(profile.opt("os"))) return null
        val report = JSONObject().put("schema", 2).put("test", JSONObject().apply {
            for (key in listOf("role", "model", "os", "app", "app_build", "firmware")) {
                (profile.opt(key) as? String)?.takeIf { validText(it) }?.let { put(key, it.trim()) }
            }
            copyFlags(profile, "screen_on", "service_running", "app_active", "bluetooth_on", "nearby_permission",
                "power_save", "battery_optimized", "background_restricted")
            copyTokens(profile, "transport" to transports, "handshake" to handshakes, "app_state" to appStates)
        })
        for (key in listOf("attempts", "peer_attempts")) {
            val source = body.optJSONArray(key)
            report.put(key, JSONArray().apply {
                for (i in 0 until minOf(source?.length() ?: 0, 2)) {
                    source?.optJSONObject(i)?.let { connectionAttempt(it, key == "peer_attempts") }?.let(::put)
                }
            })
        }
        val probes = body.optJSONArray("audio_probes")
        report.put("audio_probes", JSONArray().apply {
            for (i in 0 until minOf(probes?.length() ?: 0, 6)) {
                val probe = probes?.optJSONObject(i) ?: continue
                val id = probe.optString("diagnostic_id")
                if (!validId(id)) continue
                put(JSONObject().put("diagnostic_id", id).apply {
                    copyFlags(probe, "offered", "active", "downlink_played")
                })
            }
        })
        // Receiver-side diagnostic timeline (iOS records ble/lan/call events locally)
        // and link state, allowlisted token by token so no names or numbers can ride
        // along. Accept both key spellings; emit the canonical "events".
        report.copyTokens(body, "transport" to transports, "handshake" to handshakes, "app_state" to appStates)
        body.optJSONObject("state")?.let { state ->
            report.put("state", JSONObject().apply {
                copyTokens(state, "transport" to transports, "handshake" to handshakes,
                    "app_state" to appStates)
                copyFlags(state, "lan_authenticated", "ble_connecting", "control_subscribed",
                    "received_capabilities", "ringing_call")
            })
        }
        val events = body.optJSONArray("events") ?: body.optJSONArray("diagnostic_events")
        val keptEvents = JSONArray().apply {
            val total = events?.length() ?: 0
            for (i in maxOf(0, total - 40) until total) {
                events?.optJSONObject(i)?.let(::diagnosticEvent)?.let(::put)
            }
        }
        report.put("events", keptEvents)
        // Events are the newest evidence but also the bulkiest addition: shed the
        // oldest ones to fit the cap instead of rejecting the whole report.
        while (keptEvents.length() > 0 &&
            report.toString().toByteArray(Charsets.UTF_8).size > 7_000) keptEvents.remove(0)
        return report.takeIf { it.toString().toByteArray(Charsets.UTF_8).size <= 7_000 }
    }

    private val transports = setOf("ble", "bluetooth", "wifi", "lan", "none", "unknown")
    private val handshakes = setOf("idle", "connecting", "discovering", "discovered", "subscribed",
        "hello_sent", "hello_received", "server_hello", "ready", "authenticating", "authenticated",
        "complete", "failed", "timeout", "timed_out", "disconnected", "unknown")
    private val appStates = setOf("active", "foreground", "inactive", "background", "suspended",
        "terminated", "unknown")
    private val callStates = setOf("ringing", "connecting", "active", "answered", "declined",
        "ended", "held", "disconnected", "unknown")
    private val eventCodes = setOf(
        "ble_connected", "ble_disconnected", "ble_link_reset", "ble_authenticated",
        "ble_handshake_timeout", "ble_subscribed", "ble_discovered", "ble_advertising",
        "lan_connected", "lan_authenticated", "lan_disconnected", "transport_changed",
        "diagnostic_request_received", "diagnostic_report_sent",
        "call_received", "call_ringing", "call_presented", "ring_presented", "ring_received",
        "ring_suppressed", "fallback_posted",
        "callkit_reported", "callkit_failed", "callkit_refused", "call_answered", "call_declined",
        "call_ended", "call_failed", "call_reconnecting",
        "call_audio_offered", "call_audio_active", "call_audio_failed", "call_audio_ended",
        "audio_offered", "audio_active", "audio_failed", "audio_ended",
        "app_launched", "app_active", "app_background", "app_foreground", "app_terminated"
    )

    private val reasonToken = Regex("[a-z][a-z0-9_]{0,47}")

    private fun diagnosticEvent(source: JSONObject): JSONObject? {
        val code = source.optString("code").takeIf { it in eventCodes } ?: return null
        return JSONObject().put("code", code).apply {
            (source.opt("at_ms") as? Number)?.let { at ->
                at.toLong().takeIf { it in 0..4_102_444_800_000L && it.toDouble() == at.toDouble() }
                    ?.let { put("at_ms", it) }
            }
            count(source, "elapsed_ms", 86_400_000)?.let { put("elapsed_ms", it) }
            count(source, "status", 65_535)?.let { put("status", it) }
            (source.opt("error_code") as? Number)?.let { error ->
                error.toInt().takeIf { it in -65_535..65_535 && it.toDouble() == error.toDouble() }
                    ?.let { put("error_code", it) }
            }
            source.optString("reason").takeIf { reasonToken.matches(it) }?.let { put("reason", it) }
            copyFlags(source, "during_call", "system_reconnecting", "lan_authenticated",
                "ble_connecting", "control_subscribed", "received_capabilities", "ringing_call")
            copyTokens(source, "transport" to transports, "handshake" to handshakes,
                "app_state" to appStates, "call_state" to callStates,
                "direction" to setOf("incoming", "outgoing"))
        }
    }

    private fun JSONObject.copyTokens(source: JSONObject, vararg fields: Pair<String, Set<String>>) {
        fields.forEach { (key, allowed) ->
            source.optString(key).takeIf { it in allowed }?.let { put(key, it) }
        }
    }

    private val stages = LinkStage.entries.map { it.name.lowercase() }.toSet()
    private val issues = LinkIssue.entries.map { it.name.lowercase() }.toSet()
    private val steps = stages + setOf("ping_sent", "ping_received", "pong_queued", "pong_received", "pong_decoded", "pong_rejected")

    private fun connectionAttempt(source: JSONObject, responder: Boolean): JSONObject? {
        val id = source.optString("attempt_id").takeIf(::validId) ?: return null
        val stage = source.optString("stage").takeIf { it in stages } ?: return null
        val elapsed = count(source, "elapsed_ms", 120_000) ?: return null
        val error = source.optString("error").takeIf { it in issues }
        if (error == null && stage != "round_trip") return null
        val milestones = source.optJSONArray("milestones")
        val timeline = source.optJSONArray("timeline")
        return JSONObject().put("attempt_id", id).put("observation", if (responder) "responder" else "initiator")
            .put("stage", stage).put("elapsed_ms", elapsed).put("error", error).put("status", count(source, "status", 65_535))
            .put("milestones", JSONArray((0 until minOf(milestones?.length() ?: 0, 6))
                .mapNotNull { milestones?.optString(it)?.takeIf(stages::contains) }))
            .put("timeline", JSONArray().apply {
                var previous = 0
                for (i in 0 until minOf(timeline?.length() ?: 0, 24)) {
                    val entry = timeline?.optJSONObject(i) ?: continue
                    val at = count(entry, "elapsed_ms", elapsed)?.takeIf { it >= previous } ?: continue
                    val step = entry.optString("step").takeIf { it in steps } ?: continue
                    previous = at
                    put(JSONObject().put("step", step).put("elapsed_ms", at)
                        .put("error", entry.optString("error").takeIf(issues::contains))
                        .put("status", count(entry, "status", 65_535)))
                }
            }).apply {
                if (responder) source.optJSONObject("pong_delivery")?.let { delivery ->
                    put("pong_delivery", JSONObject().apply {
                        copyFlags(delivery, "submitted", "callback", "complete", "timed_out", "abandoned")
                        put("submit_status", count(delivery, "submit_status", 65_535))
                        put("callback_status", count(delivery, "callback_status", 65_535))
                    })
                }
            }
    }

    private fun JSONObject.copyFlags(source: JSONObject, vararg keys: String) {
        keys.forEach { key -> (source.opt(key) as? Boolean)?.let { put(key, it) } }
    }

    private fun count(source: JSONObject, key: String, max: Int): Int? =
        (source.opt(key) as? Number)?.let { value -> value.toInt().takeIf { it in 0..max && it.toDouble() == value.toDouble() } }

    private fun validText(value: Any?): Boolean = value is String && value.isNotBlank() && value.length <= 128 &&
        value.none { Character.getType(it) in listOf(Character.CONTROL.toInt(), Character.FORMAT.toInt(),
            Character.SURROGATE.toInt(), Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt()) }
}
