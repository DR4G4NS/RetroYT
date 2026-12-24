package code.name.monkey.retromusic.service.notification

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = Application::class)
class PlaybackArtworkTest {
    @Test fun notificationCanBeRebuiltAfterGlideReleasesItsBitmap() {
        val source = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        val owned = source.copyForPlayback()
        val builder = NotificationCompat.Builder(RuntimeEnvironment.getApplication(), "playback")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setLargeIcon(owned)
        builder.build()
        source.recycle()
        assertNotSame(source, owned)
        assertFalse(owned.isRecycled)
        assertEquals(Color.RED, owned.getPixel(0, 0))
        // Pause/resume and favorite updates reuse the builder after the target was cleared.
        builder.setContentText("Paused").build()
        builder.setContentText("Playing").build()
    }
}
