package app.sbridge.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneToolsTest {
    @Test
    fun airplaneModeTemporarilyKeepsBluetoothOn() {
        val settings = mutableMapOf("bluetooth_apm_state" to "0")
        val result = SenderRadioTools.keepBluetoothDuringAirplane(
            read = { settings[it] ?: "null" },
            write = { key, value ->
                if (value == "null") settings.remove(key) else settings[key] = value
                true
            }
        ) {
            assertEquals(mapOf("bluetooth_apm_state" to "1", "apm_user_toggled_bluetooth" to "1"), settings)
            "verify_link"
        }
        assertEquals("verify_link", result)
        assertEquals(mapOf("bluetooth_apm_state" to "0"), settings)
    }

    @Test
    fun airplaneModeDoesNotStartWhenBluetoothCannotBePreserved() {
        val settings = mutableMapOf("bluetooth_apm_state" to "0", "apm_user_toggled_bluetooth" to "0")
        val result = SenderRadioTools.keepBluetoothDuringAirplane(
            read = { settings[it] },
            write = { key, value ->
                if (key == "apm_user_toggled_bluetooth") false else {
                    settings[key] = value
                    true
                }
            }
        ) { error("Airplane mode should not start") }
        assertEquals("unsupported", result)
        assertEquals(mapOf("bluetooth_apm_state" to "0", "apm_user_toggled_bluetooth" to "0"), settings)
    }

    @Test
    fun airplaneAcknowledgementAcceptsTheSamePairedReceiverAfterReconnect() {
        val original = ReceiverLink("paired-receiver")
        val reconnect = ReceiverLink(original.id)
        val request = RelayService.RadioCommand(original.id, "airplane-request", reconnectable = true)
        assertFalse(request.acceptsAcknowledgement(reconnect, request.id))
        request.awaitingAcknowledgement = true
        assertTrue(request.acceptsAcknowledgement(original, request.id))
        assertTrue(request.acceptsAcknowledgement(reconnect, request.id))
        assertFalse(request.acceptsAcknowledgement(ReceiverLink("other-receiver"), request.id))
        assertFalse(request.acceptsAcknowledgement(reconnect, "different-request"))
    }

    @Test
    fun carrierCodesAndRepliesRejectDialStringsAndControlCharacters() {
        assertTrue(UssdMenu.validCode("*123#"))
        assertTrue(UssdMenu.resemblesCode("*#06#"))
        assertTrue(UssdMenu.resemblesCode("*123#"))
        assertFalse(UssdMenu.resemblesCode("#31#5551234"))
        assertTrue(UssdMenu.validReply("1#"))
        for (invalid in listOf("112", "*#06#", "**04*1234*0000*0000#", "*#*#1234#*#*", "*123#\n", "*123#;id")) {
            assertFalse(invalid, UssdMenu.validCode(invalid))
        }
        assertFalse(UssdMenu.validReply("1\n2"))
        assertFalse(UssdMenu.validReply("1;id"))
    }

    @Test
    fun relayedDialsCannotHideCarrierCodesBehindPausesOrNumbers() {
        for (code in listOf("*21*123#,", "*21*123#;1", "**21*5551234#,,1", "*#06#;", "##002#", "**21*5551234#5551234",
                "*21*123#")) {
            val number = checkNotNull(RelayService.dialable(code))
            assertTrue(code, UssdMenu.dialsCode(number))
        }
        for (number in listOf("5551234", "+15551234,123#", "5551234;*21#", "#31#5551234", "*31#5551234")) {
            assertFalse(number, UssdMenu.dialsCode(checkNotNull(RelayService.dialable(number))))
        }
        assertEquals("*21*123#", UssdMenu.networkPortion("*21*123#,1;2"))
    }

    @Test
    fun menuRequiresTrustedControlsInTheSameDialog() {
        val xml = """
            <hierarchy>
              <node package="com.android.phone">
                <node package="com.android.phone" resource-id="android:id/message" text="Balance &amp; plans"/>
                <node package="com.android.phone" resource-id="com.android.phone:id/input_field" class="android.widget.EditText"
                    text="" enabled="true" bounds="[10,30][110,70]"/>
                <node package="com.android.phone" resource-id="android:id/button1" enabled="true" clickable="true" bounds="[80,75][120,120]"/>
                <node package="com.android.phone" resource-id="android:id/button2" enabled="true" clickable="true" bounds="[10,75][76,120]"/>
              </node>
            </hierarchy>
        """.trimIndent()
        val trusted = setOf("com.android.phone")
        val result = checkNotNull(UssdMenu.read(xml, trusted))
        assertEquals("Balance & plans", result.message)
        assertEquals(UssdMenu.Point(60, 50), result.field)
        assertEquals(UssdMenu.Point(100, 97), result.send)
        assertEquals(UssdMenu.Point(43, 97), result.cancel)
        assertNull(UssdMenu.read(xml.replace("android:id/button2", "android:id/button3"), trusted))
        assertNull(UssdMenu.read(xml.replace("com.android.phone:id/input_field", "com.android.phone:id/pin"), trusted))
        assertNull(UssdMenu.read(xml.replace("com.android.phone", "other.package"), trusted))
        assertThrows(IllegalArgumentException::class.java) {
            UssdMenu.read("<!DOCTYPE hierarchy [<!ENTITY file SYSTEM 'file:///local'>]><hierarchy/>", trusted)
        }
    }

    @Test
    fun preferredNetworkUsesOnlySupportedGenerationsAndPreservesFallbacks() {
        val gsm = 1L shl 15
        val lte = 1L shl 12
        val nr = 1L shl 19
        val modem = gsm or lte or nr
        assertEquals(listOf(2, 4, 5), SenderRadioTools.choices(modem))
        assertNull(SenderRadioTools.maskThrough(3, modem))
        assertEquals(gsm or lte, SenderRadioTools.maskThrough(4, modem))
        assertEquals(5, SenderRadioTools.generation(modem))
        assertNull(SenderRadioTools.generation(0))
    }

    @Test
    fun bluetoothStateRequiresAnExplicitUnambiguousReport() {
        assertEquals(true, SenderRadioTools.bluetoothTethering("  mTetherOn: true\n"))
        assertEquals(false, SenderRadioTools.bluetoothTethering("  isTetheringOn=false\n"))
        assertEquals(true, SenderRadioTools.bluetoothTethering("tetheringOn = true\n"))
        assertNull(SenderRadioTools.bluetoothTethering("Adapter is ON; no PAN status"))
        assertNull(SenderRadioTools.bluetoothTethering("mTetherOn: true\nisTetheringOn: false"))
    }

    @Test
    fun scanModeRestoreOnlyUndoesOurDiscoverableChange() {
        val discoverable = android.bluetooth.BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE
        val connectable = android.bluetooth.BluetoothAdapter.SCAN_MODE_CONNECTABLE
        val none = android.bluetooth.BluetoothAdapter.SCAN_MODE_NONE
        assertEquals(connectable, SenderRadioTools.scanModeToRestore(connectable, discoverable))
        assertEquals(none, SenderRadioTools.scanModeToRestore(none, discoverable))
        assertEquals(connectable, SenderRadioTools.scanModeToRestore(discoverable, discoverable))
        // Already reverted by timeout, or we never changed it: leave the mode alone.
        assertNull(SenderRadioTools.scanModeToRestore(connectable, connectable))
        assertNull(SenderRadioTools.scanModeToRestore(null, discoverable))
        assertNull(SenderRadioTools.scanModeToRestore(connectable, null))
    }
}
