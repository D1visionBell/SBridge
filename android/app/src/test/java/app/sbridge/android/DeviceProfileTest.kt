package app.sbridge.android

import app.sbridge.android.DeviceProfile.Support
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfileTest {

    @Test fun shizukuFailuresDoNotIncludeExceptionText() {
        assertEquals(AudioSetupDiagnostics.ShizukuIssue.BIND_TIMEOUT,
            AudioSetupDiagnostics.launchIssue(java.util.concurrent.TimeoutException()))
        assertEquals(AudioSetupDiagnostics.ShizukuIssue.DENIED, AudioSetupDiagnostics.launchIssue(SecurityException()))
        assertEquals(AudioSetupDiagnostics.ShizukuIssue.COMPONENT_NOT_READY,
            AudioSetupDiagnostics.launchIssue(CallAudio.Setup.ComponentNotReady()))
        assertEquals(AudioSetupDiagnostics.ShizukuIssue.LAUNCH_FAILED, AudioSetupDiagnostics.launchIssue(Exception("private")))
    }


    @Test fun cacheAndWirelessErrorsAreBounded() {
        assertTrue(AudioSetupDiagnostics.fresh(0, true))
        assertTrue(!AudioSetupDiagnostics.fresh(-1, true))
        assertTrue(!AudioSetupDiagnostics.fresh(86_400_000, true))
        assertTrue(!AudioSetupDiagnostics.fresh(1, false))
        assertEquals(AudioSetupDiagnostics.Failure.PORT_NOT_FOUND, AudioSetupDiagnostics.classify(LocalAdb.PortNotFound()))
        assertEquals(AudioSetupDiagnostics.Failure.IDENTITY_UNVERIFIED, AudioSetupDiagnostics.classify(AdbIdentity.Unverified()))
        assertEquals(AudioSetupDiagnostics.Failure.OTHER, AudioSetupDiagnostics.classify(Exception("private data")))
        assertEquals("unknown", DeviceProfile.buildLabel(" "))
        assertEquals(64, DeviceProfile.buildLabel("a".repeat(90)).length)
        assertEquals("OEM_1_", DeviceProfile.buildLabel("OEM#1\n"))
    }

    @Test fun largeReceiverAttachmentsKeepRecentAudioWithinTheReportLimit() {
        val attempts = (1..8).map { mapOf("attempt" to it, "fixture" to "x".repeat(700)) }
        val report = mapOf("audio_attempts" to attempts, "receiver_reports" to List(2) { "r".repeat(7100) },
            "connection_test" to "c".repeat(4000), "audio_tests" to List(6) { "t".repeat(220) })
        val result = DeviceProfile.encodeLocalReport(report, emptyList(), emptyList())
        assertTrue(result.size <= 16 * 1024)
        assertTrue(result.decodeToString().contains("\"attempt\":8"))
        assertTrue(result.decodeToString().contains("\"receiver_reports\""))
    }

    @Test fun relaySupportNeedsBluetoothOnToJudgeAdvertising() {
        assertEquals(Support.UNSUPPORTED, DeviceProfile.relaySupport(false, null, null).support)
        assertEquals(Support.UNKNOWN, DeviceProfile.relaySupport(true, false, null).support)
        assertEquals(Support.UNSUPPORTED, DeviceProfile.relaySupport(true, true, false).support)
        assertEquals(Support.READY, DeviceProfile.relaySupport(true, true, true).support)
    }

    @Test fun callAudioSupportSeparatesFirmwareLimitsFromSetup() {
        assertEquals(Support.UNSUPPORTED, DeviceProfile.callAudioSupport(36, false, "ROOT", true).support)
        assertEquals(Support.UNSUPPORTED, DeviceProfile.callAudioSupport(32, true, "ROOT", null).support)
        assertEquals(Support.UNKNOWN, DeviceProfile.callAudioSupport(34, true, "SHIZUKU", false).support)
        assertEquals(Support.NEEDS_SETUP, DeviceProfile.callAudioSupport(34, true, null, null).support)
        assertEquals(Support.NEEDS_SETUP, DeviceProfile.callAudioSupport(34, true, "SHIZUKU", null).support)
        assertEquals(Support.READY, DeviceProfile.callAudioSupport(34, true, "SHIZUKU", true).support)
    }

    @Test fun listsBackgroundRisks() {
        assertEquals(emptyList<String>(), DeviceProfile.backgroundRisks(true, false, 10, false, true))
        val risks = DeviceProfile.backgroundRisks(false, true, 45, true, false)
        assertEquals(5, risks.size)
        assertTrue(risks.first().startsWith("battery optimization"))
    }

    @Test fun readsInterceptableFromComponentDiagnostics() {
        assertEquals(true, DeviceProfile.interceptable("Device: x\nInterceptable: true mode=0 telephony tx=true rx=true"))
        assertEquals(false, DeviceProfile.interceptable("Interceptable: false mode=0"))
        assertNull(DeviceProfile.interceptable(null))
        assertNull(DeviceProfile.interceptable("no component line"))
        assertNull(DeviceProfile.interceptable("Interceptable: null mode=2 telephony tx=false rx=true"))
    }

    @Test fun namesExitReasons() {
        assertEquals("low_memory", DeviceProfile.exitReason(3))
        assertEquals("user_requested", DeviceProfile.exitReason(10))
        assertEquals("package_updated", DeviceProfile.exitReason(16))
        assertEquals("reason_99", DeviceProfile.exitReason(99))
    }

    @Test fun writesJson() {
        val json = DeviceProfile.json(linkedMapOf(
            "text" to "a\"b\\c\nd", "n" to 3, "ok" to true, "none" to null,
            "list" to listOf(1L, "x"), "nested" to mapOf("k" to "v")
        ))
        assertEquals("""{"text":"a\"b\\c\nd","n":3,"ok":true,"none":null,"list":[1,"x"],"nested":{"k":"v"}}""", json)
    }

    @Test fun oversizedReportsKeepAudioAttemptsAndTrimOlderEvents() {
        val audio = List(40) { index -> mapOf("code" to "AUDIO_TRANSPORT", "elapsed_ms" to index,
            "attempt" to 10, "path" to "bluetooth", "route" to "redirect", "direction" to "uplink_received") }
        val events = List(40) { index -> mapOf("code" to "BLE_DROPPED", "elapsed_ms" to index,
            "reason" to "gatt_indication_timeout", "source" to "sender", "status" to 100,
            "screen_on" to true, "relay_running" to true) }
        val attempts = List(8) { index -> mapOf("attempt" to index + 1, "elapsed_ms" to index,
            "stage" to "capture_stalled", "route" to "redirect", "active_route" to "redirect",
            "duration_ms" to Int.MAX_VALUE, "received_ms" to Int.MAX_VALUE, "voiced_ms" to Int.MAX_VALUE,
            "missing_ms" to Int.MAX_VALUE, "downlink_ms" to Int.MAX_VALUE, "written_receiver_bytes" to 1_000_000_000_000L,
            "overflow_frames" to Int.MAX_VALUE, "expired_frames" to Int.MAX_VALUE, "output_type" to 18,
            "first_pcm_ms" to Int.MAX_VALUE, "underruns" to Int.MAX_VALUE, "microphone_muted" to true,
            "mute_requested" to true, "trial" to index, "read_error" to -6) }
        val device = listOf("manufacturer", "brand", "model", "device", "incremental", "release", "security_patch", "soc")
            .associateWith { "گوشی".repeat(32) }
        val report = mapOf("profile" to mapOf("device" to device), "event_details" to events,
            "recent_events" to List(40) { "AUDIO_TRANSPORT" }, "audio_details" to audio, "audio_attempts" to attempts)
        assertTrue(DeviceProfile.json(report).toByteArray().size > 16 * 1024)
        val result = DeviceProfile.encodeLocalReport(report, events, audio)
        assertTrue(result.size <= 16 * 1024)
        assertTrue(result.decodeToString().contains("\"audio_attempts\":${DeviceProfile.json(attempts)}"))
        assertTrue(result.decodeToString().contains("\"audio_details\":${DeviceProfile.json(audio)}"))
    }
}
