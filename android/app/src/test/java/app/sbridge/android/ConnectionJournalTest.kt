package app.sbridge.android

import app.sbridge.android.ConnectionJournal.Code
import app.sbridge.android.ConnectionJournal.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionJournalTest {
    @Test fun handshakeAndAudioStallsExportOnlyFixedFields() {
        val events = ConnectionJournal.reportEvents(listOf(
            Entry(10, Code.BLE_HANDSHAKE_TIMEOUT, "subscribed=true, hello=false, name=private"),
            Entry(11, Code.BLE_HANDSHAKE_TIMEOUT, "subscribed=private, hello=unknown")), 10)
        assertEquals(true, events[0]["subscribed"])
        assertEquals(false, events[0]["hello"])
        assertNull(events[0]["name"])
        assertEquals(setOf("elapsed_ms", "code"), events[1].keys)
        val prefix = "attempt=1 stage=inject_stalled route=normal voiced_ms=10 received_ms=10 stall="
        assertEquals("write_zero", AudioDiagnostics.attempt(prefix + "write_zero")?.get("stall"))
        assertNull(AudioDiagnostics.attempt(prefix + "private"))
    }
    @Test fun audioPathNamesLocalTransports() {
        val path = ConnectionJournal.audioPath(CallMedia.GATT, "gatt_completed")
        assertEquals("path=bluetooth, media=gatt, stage=gatt_completed", path)
        assertEquals("path=wifi, media=wifi, stage=udp_submitted",
            ConnectionJournal.audioPath(CallMedia.WIFI, "udp_submitted"))
        val report = ConnectionJournal.reportEvents(listOf(
            Entry(10, Code.AUDIO_TRANSPORT, "$path, direction=downlink_sent, attempt=1")), 10).single()
        assertEquals("bluetooth", report["path"])
        assertEquals("gatt", report["media"])
        assertEquals("downlink_sent", report["direction"])
    }


    @Test fun channelCloseAndHandoverOnlyExportKnownLabels() {
        val events = ConnectionJournal.reportEvents(listOf(
            Entry(456000, Code.AUDIO_TRANSPORT, "path=bluetooth, media=coc, source=peer, coc_close=write_timeout"),
            Entry(456010, Code.AUDIO_TRANSPORT, "media=gatt, fallback=true, handover=confirmed, attempt=5"),
            Entry(456020, Code.AUDIO_TRANSPORT, "source=private, coc_close=raw, handover=arbitrary")
        ), since = 456000)
        assertEquals("write_timeout", events[0]["coc_close"])
        assertEquals("peer", events[0]["source"])
        assertEquals("confirmed", events[1]["handover"])
        assertEquals(setOf("code", "elapsed_ms"), events[2].keys)
    }

    @Test fun audioFailureRetainsAttemptAfterLongMessageWithoutExportingTheMessage() {
        val failure = Entry(10, Code.AUDIO_FAILED, "a".repeat(160) + ", attempt=4, routeFailed=true, route=redirect")
        val stored = requireNotNull(ConnectionJournal.decode(ConnectionJournal.encode(failure)))
        assertEquals(mapOf("code" to "AUDIO_FAILED", "elapsed_ms" to 0L, "attempt" to 4, "route_failed" to true,
            "route" to "redirect"), ConnectionJournal.reportEvents(listOf(stored), 10).single())
    }

    @Test fun comparisonKeepsSuccessAcrossStopAndOnlyExportsKnownRouteEvidence() {
        val common = "diagnostic_id=10000000-0000-4000-8000-000000000001, attempt=2, mode=redirect, " +
            "media=coc, active_mode=redirect, downlink_played=true, uplink_reached=true, state="
        val result = ConnectionJournal.reportCalibration(listOf(
            Entry(10, Code.AUDIO_CALIBRATION, common + "passed"),
            Entry(20, Code.AUDIO_CALIBRATION, common + "ended")))
        assertEquals("passed", result.single()["state"])
        val events = ConnectionJournal.reportEvents(listOf(
            Entry(10, Code.AUDIO_ATTEMPT, "selection=manual_redirect, media=gatt"),
            Entry(20, Code.UPLINK_CHECK, "result=REACHED, direct=NONE"),
            Entry(30, Code.UPLINK_CHECK, "direct=raw, media=private")), 10)
        assertEquals("manual_redirect", events[0]["selection"])
        assertEquals("none", events[1]["direct"])
        assertEquals(setOf("code", "elapsed_ms"), events[2].keys)
    }

    @Test fun linkEventsKeepBoundedMtu() {
        val events = ConnectionJournal.reportEvents(listOf(
            Entry(10, Code.BLE_CONNECTED, "mtu=517"),
            Entry(11, Code.BLE_AUTHENTICATED, "mtu=247, links=1, audio=true"),
            Entry(12, Code.BLE_CONNECTED, "mtu=9999")), 10)
        assertEquals(517, events[0]["mtu"])
        assertEquals(247, events[1]["mtu"])
        assertEquals(1, events[1]["links"])
        assertEquals(true, events[1]["audio"])
        assertNull(events[2]["mtu"])
        assertEquals("stack_disconnected", ConnectionJournal.dropReason("Gatt closed by stack"))
    }

    @Test fun encodesAndDecodesEntries() {
        val entry = Entry(1_700_000_000_000, Code.BLE_DROPPED, "Gatt closed by stack, status=8")
        assertEquals(entry, ConnectionJournal.decode(ConnectionJournal.encode(entry)))
        assertNull(ConnectionJournal.decode("not a line"))
        assertNull(ConnectionJournal.decode("12\tNO_SUCH_CODE\tx"))
    }

    @Test fun cleanKeepsShortPlainDetails() {
        assertEquals("route=normal, downlink=40ms", ConnectionJournal.clean("route=normal, downlink=40ms"))
        assertEquals("tabnewline", ConnectionJournal.clean("tab\tnew\nline"))
        assertEquals(96, ConnectionJournal.clean("x".repeat(200)).length)
    }

    @Test fun summarizesDropsAgainstConnectedTime() {
        val hour = 3_600_000L
        val summary = ConnectionJournal.summarize(listOf(
            Entry(0, Code.RELAY_START),
            Entry(0, Code.BLE_AUTHENTICATED),
            Entry(hour, Code.BLE_DROPPED, "Gatt closed by stack, status=8"),
            Entry(hour + 1_000, Code.BLE_HANDSHAKE_TIMEOUT),
            Entry(hour + 2_000, Code.BLE_AUTHENTICATED),
            Entry(2 * hour + 2_000, Code.BLE_DROPPED, "Gatt closed by stack, status=19"),
            Entry(2 * hour + 3_000, Code.RELAY_UNCLEAN_RESTART, "process ended"),
            Entry(2 * hour + 4_000, Code.RELAY_UNCLEAN_RESTART, "after reboot")
        ))
        assertEquals(2, summary.drops)
        assertEquals(2 * hour, summary.connectedMs)
        assertEquals(1.0, summary.dropsPerHour!!, 0.001)
        assertEquals(1, summary.handshakeTimeouts)
        assertEquals(1, summary.uncleanRestarts)
        assertEquals(1, summary.reboots)
        assertEquals(listOf("Gatt closed by stack" to 2), summary.dropReasons)
    }

    @Test fun keepsConnectedTimeWhileAnyReceiverStaysLinked() {
        val summary = ConnectionJournal.summarize(listOf(
            Entry(0, Code.BLE_AUTHENTICATED),
            Entry(1_000, Code.BLE_AUTHENTICATED),
            Entry(2_000, Code.BLE_DROPPED, "Bluetooth link lost"),
            Entry(120_000, Code.BLE_SERVER_RESTART, "Reconnecting Bluetooth.")
        ))
        assertEquals(120_000, summary.connectedMs)
        assertEquals(1, summary.serverRestarts)
    }

    @Test fun countsAudioOutcomes() {
        val summary = ConnectionJournal.summarize(listOf(
            Entry(0, Code.AUDIO_OFFERED), Entry(1, Code.AUDIO_FAILED, "Android route failed, routeFailed=true"),
            Entry(2, Code.AUDIO_ROUTE_SWITCH, "to=normal"), Entry(3, Code.AUDIO_OFFERED), Entry(4, Code.AUDIO_ACTIVE)
        ))
        assertEquals(2, summary.audioOffered)
        assertEquals(1, summary.audioActive)
        assertEquals(1, summary.routeSwitches)
        assertEquals(listOf("Android route failed" to 1), summary.audioFailures)
        assertNull(summary.dropsPerHour)
    }

    @Test fun exportsOnlyStructuredEvidenceForDropsAndAudio() {
        val entries = listOf(
            Entry(5_000, Code.BLE_DROPPED, "Gatt closed by stack, status=8, screen_on=false, relay_running=true"),
            Entry(5_080, Code.BLE_LINK_ENDED, "Incoming frame failed: local-only details"),
            Entry(5_120, Code.AUDIO_TRANSPORT, "route=normal, path=bluetooth, direction=downlink_sent, " +
                "media=coc, stage=coc_write_completed, fallback=true"),
            Entry(5_100, Code.AUDIO_GUIDED_RESULT, "route=REDIRECT, guided=true, result=RECEIVER_ONLY")
        )
        val transportEntry = entries[2]
        assertEquals(transportEntry, ConnectionJournal.decode(ConnectionJournal.encode(transportEntry)))
        val events = ConnectionJournal.reportEvents(entries, since = 5_000)
        assertEquals(listOf(
            mapOf("code" to "BLE_DROPPED", "elapsed_ms" to 0L, "reason" to "stack_disconnected",
                "source" to "stack", "status" to 8, "screen_on" to false, "relay_running" to true),
            mapOf("code" to "BLE_LINK_ENDED", "elapsed_ms" to 80L, "reason" to "frame_failed_in",
                "source" to "sender", "direction" to "in"),
            mapOf("code" to "AUDIO_TRANSPORT", "elapsed_ms" to 120L, "route" to "normal", "path" to "bluetooth",
                "direction" to "downlink_sent", "fallback" to true, "media" to "coc"),
            mapOf("code" to "AUDIO_GUIDED_RESULT", "elapsed_ms" to 120L, "route" to "redirect", "guided" to true,
                "result" to "receiver_only")
        ), events)
        assertEquals(1, ConnectionJournal.summarize(entries).drops)
    }

    @Test fun retainsBoundedAudioSummariesWithoutRawDetails() {
        val detail = AudioDiagnostics.encode("attempt" to 4, "trial" to 2, "stage" to "inject",
            "route" to "normal", "active_route" to "normal", "duration_ms" to 5_000,
            "received_ms" to 800, "voiced_ms" to 500, "written_receiver_bytes" to 76_800L,
            "write_error" to -6, "microphone_muted" to true,
            "playback" to "muted", "rx_hz" to 16_000, "tx_hz" to 8_000)
        val entries = (1..9).map { Entry(5_000 + it.toLong(), Code.AUDIO_EVIDENCE, detail) } +
            Entry(5_010, Code.AUDIO_EVIDENCE, "$detail audio=private")
        val persisted = entries.mapNotNull { ConnectionJournal.decode(ConnectionJournal.encode(it)) }
        val reports = ConnectionJournal.reportAudioAttempts(persisted, 5_000)
        assertEquals(8, reports.size)
        assertEquals(2L, reports.first()["elapsed_ms"])
        assertEquals(4, reports.last()["attempt"])
        assertEquals(500, reports.last()["voiced_ms"])
        assertEquals(76_800L, reports.last()["written_receiver_bytes"])
        assertEquals(-6, reports.last()["write_error"])
        assertEquals(true, reports.last()["microphone_muted"])
        assertEquals("muted", reports.last()["playback"])
        assertEquals(16_000, reports.last()["rx_hz"])
        assertEquals(8_000, reports.last()["tx_hz"])
        val extra = " direct=none handset_method=mute uplink_check=reached mic_trial=false" +
            " telephony_rx=true telephony_tx=true interceptable=true"
        assertEquals("none", AudioDiagnostics.attempt(detail + extra)?.get("direct"))
        assertNull(AudioDiagnostics.attempt("$detail direct=raw"))
        assertNull(AudioDiagnostics.attempt("$detail handset_method=private"))
        assertNull(AudioDiagnostics.attempt("$detail uplink_check=false"))
        val digital = "$detail$extra tap_hz=16000 tap_state=matched tap_score=8 reply_score=0"
        assertEquals(8, AudioDiagnostics.attempt(digital)?.get("tap_score"))
        assertNull(AudioDiagnostics.attempt("$detail tap_state=private"))
        assertNull(AudioDiagnostics.attempt("$detail reply_score=10"))
        assertNull(AudioDiagnostics.attempt(detail.replace("playback=muted", "playback=private")))
        assertNull(AudioDiagnostics.attempt(detail.replace("tx_hz=8000", "tx_hz=8888")))
        assertNull(AudioDiagnostics.attempt("$detail attempt=5"))
        assertNull(AudioDiagnostics.attempt(detail.replace("voiced_ms=500", "voiced_ms=900")))
    }

    @Test fun frameFailuresExportDirectionAndExceptionNameOnly() {
        val events = ConnectionJournal.reportEvents(listOf(
            Entry(10, Code.BLE_DROPPED, "Incoming frame failed, direction=in, error=IllegalStateException, screen_on=true"),
            Entry(20, Code.BLE_DROPPED, "Outgoing frame failed, direction=out, error=AEADBadTagException"),
            Entry(30, Code.BLE_LINK_ENDED, "Outgoing frame failed: SecurityException"),
            Entry(40, Code.BLE_LINK_ENDED, "Incoming frame failed, direction=in, error=private")
        ), since = 10)
        assertEquals("frame_failed_in", events[0]["reason"])
        assertEquals("in", events[0]["direction"])
        assertEquals("IllegalStateException", events[0]["error"])
        assertEquals("frame_failed_out", events[1]["reason"])
        assertEquals("out", events[1]["direction"])
        assertEquals("AEADBadTagException", events[1]["error"])
        assertEquals("frame_failed_out", events[2]["reason"])
        assertEquals("SecurityException", events[2]["error"])
        assertEquals("frame_failed_in", events[3]["reason"])
        assertNull(events[3]["error"])
    }

    @Test fun callEventsExportOnlyFixedTokens() {
        val events = ConnectionJournal.reportEvents(listOf(
            Entry(10, Code.CALL_DETECTED, "source=callback, state=ringing, sim=known"),
            Entry(20, Code.CALL_DROPPED, "source=broadcast, state=ringing, sim=aggregate, reason=no_sim_resolved"),
            Entry(30, Code.CALL_PUBLISHED, "source=publish, state=ringing, result=sent"),
            Entry(40, Code.CALL_DROPPED, "source=incall, state=ringing, reason=not_shareable_not_sim_account"),
            Entry(50, Code.CALL_DETECTED, "source=private, state=ringing, reason=+12025550123, number=+12025550123")
        ), since = 10)
        assertEquals(mapOf("code" to "CALL_DETECTED", "elapsed_ms" to 0L, "source" to "callback",
            "state" to "ringing", "sim" to "known"), events[0])
        assertEquals("no_sim_resolved", events[1]["reason"])
        assertEquals("aggregate", events[1]["sim"])
        assertEquals("sent", events[2]["result"])
        assertEquals("not_shareable_not_sim_account", events[3]["reason"])
        // Unknown sources/reasons and any number-shaped detail never export.
        assertEquals(mapOf("code" to "CALL_DETECTED", "elapsed_ms" to 40L, "state" to "ringing"), events[4])
    }

    @Test fun exportsOnlyKnownComponentFields() {
        val prefix = AudioDiagnostics.COMPONENT_PREFIX
        val detail = "identity=shell bridge=44 telephony_tx=true call_audio_interception=false"
        assertEquals(mapOf("identity" to "shell", "bridge" to 44, "telephony_tx" to true,
            "call_audio_interception" to false), AudioDiagnostics.component("header\n$prefix$detail\nraw log"))
        assertNull(AudioDiagnostics.component("$prefix$detail uid=2000"))
        assertNull(AudioDiagnostics.component("older helper diagnostic"))
    }
}
