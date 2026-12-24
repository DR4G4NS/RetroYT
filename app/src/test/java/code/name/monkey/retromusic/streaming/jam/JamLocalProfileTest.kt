package code.name.monkey.retromusic.streaming.jam

import android.app.Application
import android.graphics.Bitmap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JamLocalProfileTest {
    @Test fun aMissingAvatarAndBoundedJpegAreAccepted() {
        assertTrue(validJamAvatar(byteArrayOf()))
        assertTrue(validJamAvatar(image(96, 96, Bitmap.CompressFormat.JPEG)))
    }

    @Test fun oversizedDimensionsAreRejectedEvenWhenTheCompressedFileIsSmall() {
        val compressed = image(512, 512, Bitmap.CompressFormat.JPEG)
        assertTrue(compressed.size < JAM_AVATAR_MAX_BYTES)
        assertFalse(validJamAvatar(compressed))
    }

    @Test fun malformedOtherFormatsAndOversizedPayloadsAreRejected() {
        assertFalse(validJamAvatar(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0, 0)))
        assertFalse(validJamAvatar(image(96, 96, Bitmap.CompressFormat.PNG)))
        assertFalse(validJamAvatar(ByteArray(JAM_AVATAR_MAX_BYTES + 1)))
    }

    private fun image(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { output ->
                bitmap.compress(format, 84, output)
                output.toByteArray()
            }
        } finally { bitmap.recycle() }
    }
}
