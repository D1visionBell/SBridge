package app.sbridge.receiver

import app.sbridge.android.PairKey
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

private val qrHints = mapOf(DecodeHintType.TRY_HARDER to true)

internal fun decodePairingQr(source: LuminanceSource): ByteArray? = try {
    val code = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), qrHints)
    PairKey.parseQr(code.text)
} catch (_: ReaderException) {
    null
}

internal fun decodeCameraQr(luma: ByteBuffer, width: Int, height: Int, rowStride: Int): ByteArray? {
    // Camera buffers may omit the trailing padding after the last row.
    val size = (height - 1) * rowStride + width
    if (luma.remaining() < size) return null
    val pixels = ByteArray(size)
    luma.get(pixels)
    return decodePairingQr(PlanarYUVLuminanceSource(pixels, rowStride, height, 0, 0, width, height, false))
}
