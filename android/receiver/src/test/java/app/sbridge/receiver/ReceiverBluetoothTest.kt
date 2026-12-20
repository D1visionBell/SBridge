package app.sbridge.receiver

import android.Manifest.permission
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverBluetoothTest {
    @Test
    fun usesLocationOnlyOnLegacyAndroid() {
        for (sdk in 29..30) {
            assertTrue(ReceiverBluetooth.needsLocation(sdk))
            assertArrayEquals(arrayOf(permission.ACCESS_FINE_LOCATION), ReceiverBluetooth.permissions(sdk))
        }
        for (sdk in listOf(31, 36)) {
            assertFalse(ReceiverBluetooth.needsLocation(sdk))
            assertArrayEquals(arrayOf(permission.BLUETOOTH_SCAN, permission.BLUETOOTH_CONNECT),
                ReceiverBluetooth.permissions(sdk))
        }
    }
}
