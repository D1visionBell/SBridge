package app.sbridge.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.util.Base64
import java.io.ByteArrayOutputStream

object ContactPhoto {
    // Both receivers accept at most 2,048 Base64 characters per directory photo.
    fun syncThumbnail(source: Bitmap): ByteArray? =
        jpeg(source, 64, 1536) ?: jpeg(source, 48, 1536) ?: jpeg(source, 32, 1536)

    fun decode(value: String?): Bitmap? {
        if (value == null || value.length !in 4..16384) return null
        return runCatching {
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outMimeType != "image/jpeg" || bounds.outWidth !in 1..256 || bounds.outHeight !in 1..256) return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    fun jpeg(source: Bitmap, size: Int = 160, limit: Int = 12_288): ByteArray? {
        val square = ThumbnailUtils.extractThumbnail(source, size, size)
        val output = ByteArrayOutputStream()
        for (quality in listOf(82, 64, 45, 28)) {
            output.reset()
            if (square.compress(Bitmap.CompressFormat.JPEG, quality, output) && output.size() <= limit)
                return output.toByteArray()
        }
        return null
    }
}
