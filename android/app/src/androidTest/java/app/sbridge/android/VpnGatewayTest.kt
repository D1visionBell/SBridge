package app.sbridge.android

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.sun.jna.Native
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class VpnGatewayTest {
    @Test fun sharingGrantSurvivesReopenAndOnlyForgettingItsOwnerRevokesIt() {
        val scope = "test." + UUID.randomUUID()
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int) =
                base.getSharedPreferences(scope, Context.MODE_PRIVATE)
        }
        try {
            val paired = PairedReceivers(context)
            assertNull(paired.vpnReceiver)
            paired.vpnReceiver = "one"
            PairedReceivers(context).forget("two")
            assertEquals("one", PairedReceivers(context).vpnReceiver)
            paired.vpnReceiver = null
            assertNull(PairedReceivers(context).vpnReceiver)
            paired.vpnReceiver = "one"
            paired.forget("one")
            assertNull(PairedReceivers(context).vpnReceiver)
        } finally { base.deleteSharedPreferences(scope) }
    }

    @Test fun nativeGatewayReturnsFreshCredentialsAndHonorsSessionIdentity() {
        val lib = Native.load("sbridgevpn", VpnGatewayLib::class.java)
        val output = ByteArray(4096)
        // Loopback only. No client connects and no outbound socket is created.
        fun open() = lib.OpenGateway(1L, "127.0.0.1", "127.0.0.2", "10.1.1.1", "", 0, output, output.size)
        fun token() = JSONObject(output.decodeToString(0, output.indexOf(0))).getString("token")
        val first = open()
        assertTrue(first > 0)
        var second = 0
        try {
            val old = token()
            second = open()
            assertTrue(second > 0)
            assertNotEquals(old, token())
            lib.CloseGateway(first)
            assertEquals(1, lib.GatewayAlive(second))
        } finally {
            lib.CloseGateway(first)
            lib.CloseGateway(second)
        }
        assertEquals(0, lib.GatewayAlive(second))
    }
}
