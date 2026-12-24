package code.name.monkey.retromusic.streaming

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StreamingPlaybackHandoffTest {
    @Test fun localPlaybackWithdrawsTheSystemMetadataWithoutLosingTheStreamingQueueOrCursor() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val tracks = listOf(track("abcdefghijk", "First"), track("01234567890", "Second"))
            player.setMediaItems(tracks.map { it.toMediaItem() }, 1, 42_000L)
            val entryIds = (0 until player.mediaItemCount).map {
                player.getMediaItemAt(it).mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID)
            }
            assertTrue(entryIds.all { it != null })
            assertEquals(entryIds.size, entryIds.distinct().size)
            player.play()
            val saved = StreamingPlaybackSnapshot(tracks, 1, 42_000L,
                shuffleEnabled = true, shuffleSeed = 7L, shuffleOrder = listOf(1, 0))
            val held = StreamingPlaybackHandoff.capture(player, saved)!!

            StreamingPlaybackHandoff.withdraw(player)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, player.mediaItemCount)
            assertTrue(player.currentTimeline.isEmpty)
            assertNull(player.mediaMetadata.title)
            assertFalse(player.playWhenReady)
            assertEquals(saved, held.saved)

            player.setMediaItems(held.items, held.index, held.positionMs)
            assertEquals(listOf("abcdefghijk", "01234567890"),
                (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(42_000L, player.currentPosition)
            assertEquals(entryIds, (0 until player.mediaItemCount).map {
                player.getMediaItemAt(it).mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID)
            })
            assertEquals("Second", player.mediaMetadata.title.toString())
            assertFalse(player.playWhenReady)
        } finally { player.release() }
    }

    @Test fun downloadedVideoResumesFromTheRetainedContentUriWithoutPersistingDevicePermissions() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val uri = Uri.parse("content://media/external/video/media/42")
            val item = MediaItem.Builder().setMediaId(uri.toString()).setUri(uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle("Video").build()).build()
            player.setMediaItem(item, 8_500L)
            val held = StreamingPlaybackHandoff.capture(player, null)!!

            StreamingPlaybackHandoff.withdraw(player)
            player.setMediaItems(held.items, held.index, held.positionMs)

            assertNull(held.saved)
            assertEquals(uri, player.currentMediaItem?.localConfiguration?.uri)
            assertEquals(8_500L, player.currentPosition)
        } finally { player.release() }
    }

    private fun track(id: String, title: String) = StreamingTrack(id, title, "Artist", 120_000L, null)
}
