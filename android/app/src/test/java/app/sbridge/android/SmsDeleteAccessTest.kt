package app.sbridge.android

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class SmsDeleteAccessTest {
    @Test fun activeShizukuCanGrantAccessWithoutWirelessPairing() {
        var granted = false
        val result = grantSmsDeleteAccess(shizuku = { granted = true }, wireless = null, discoverPort = true) { granted }
        assertEquals(SmsDeleteGrant.GRANTED, result)
    }

    @Test fun failedShizukuFallsBackToWirelessPairing() {
        var granted = false
        val result = grantSmsDeleteAccess(shizuku = { throw IOException("service stopped") },
            wireless = { granted = true }, discoverPort = true) { granted }
        assertEquals(SmsDeleteGrant.GRANTED, result)
    }

    @Test fun failedDiscoveryCanAskForTheConnectPort() {
        val noPort: () -> Unit = { throw LocalAdb.PortNotFound() }
        assertEquals(SmsDeleteGrant.NEEDS_CONNECT_PORT, grantSmsDeleteAccess(null, noPort, true) { false })
        assertEquals(SmsDeleteGrant.WIRELESS_UNAVAILABLE, grantSmsDeleteAccess(null, noPort, false) { false })
    }

    @Test fun successfulShellDoesNotReplaceCheckingActualAccess() {
        assertEquals(SmsDeleteGrant.DENIED, grantSmsDeleteAccess(null, {}, true) { false })
        var attempted = false
        assertEquals(SmsDeleteGrant.GRANTED, grantSmsDeleteAccess({ attempted = true }, null, true) { true })
        assertFalse(attempted)
    }

    @Test fun commandOnlyTargetsTheLocalSenderPackageAndItsUser() {
        assertEquals("cmd appops set --user 10 app.sbridge.android WRITE_SMS allow",
            SenderSmsInbox.deleteAccessCommand("app.sbridge.android", 1_012_345))
        assertThrows(IllegalArgumentException::class.java) {
            SenderSmsInbox.deleteAccessCommand("another.package", 1_012_345)
        }
    }
}
