package app.sbridge.receiver

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Base64

class PairingQrTest {
    @Test fun readsPairingCodeFromRotatedFrameWithPaddedRows() {
        val key = ByteArray(32) { it.toByte() }
        val code = "xcall:v1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        assertArrayEquals(key, scanFrame(code))
    }

    @Test fun ignoresOtherQrCodesAndTruncatedFrames() {
        assertNull(scanFrame("https://example.com/"))
        assertNull(decodeCameraQr(ByteBuffer.allocate(3), 2, 2, 4))
    }

    @Test fun keepsOnlyTheSelectedCodeUntilThePreviousServiceStops() {
        val pairing = Pairing()
        val previous = ByteArray(32) { 1 }
        val selected = ByteArray(32) { 2 }
        pairing.replace(previous)
        pairing.replace(selected)

        assertArrayEquals(ByteArray(32), previous)
        assertNull(pairing.take(serviceRunning = true))
        assertArrayEquals(ByteArray(32) { 2 }, pairing.take(serviceRunning = false))
        assertNull(pairing.take(serviceRunning = false))
    }

    @Test fun cancellationClearsTheCodeWaitingForThePreviousService() {
        val pairing = Pairing()
        val selected = ByteArray(32) { 1 }
        pairing.replace(selected)
        assertNull(pairing.take(serviceRunning = true))

        pairing.clear()

        assertArrayEquals(ByteArray(32), selected)
        assertNull(pairing.take(serviceRunning = false))
    }

    private fun scanFrame(text: String): ByteArray? {
        val side = 240
        val stride = 256
        val qr = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, side, side)
        val frame = ByteBuffer.allocate((side - 1) * stride + side)
        for (y in 0 until side) {
            for (x in 0 until side) {
                frame.put(y * stride + x, if (qr[y, side - 1 - x]) 0 else 255.toByte())
            }
        }
        return decodeCameraQr(frame, side, side, stride)
    }
}
