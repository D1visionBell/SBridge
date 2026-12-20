package app.sbridge.android

import android.graphics.Bitmap
import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPhotoTest {
    @Test fun boundedRoundTrip() {
        val bitmap = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        for ((size, limit) in listOf(160 to 12288, 64 to 1536)) {
            val bytes = checkNotNull(ContactPhoto.jpeg(bitmap, size, limit))
            assertTrue(bytes.size <= limit)
            val decoded = checkNotNull(ContactPhoto.decode(Base64.encodeToString(bytes, Base64.NO_WRAP)))
            assertEquals(size, decoded.width)
            assertEquals(size, decoded.height)
        }
    }

    @Test fun rejectsMalformedAndOversizedPhotos() {
        assertNull(ContactPhoto.decode("abcd"))
        assertNull(ContactPhoto.decode("a".repeat(16385)))
        assertNull(ContactPhoto.decode(""))
    }
}
