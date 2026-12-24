package code.name.monkey.retromusic.streaming

import android.app.Application
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StreamingQueuePlaybackOrderTest {
    @Test fun firstUpcomingEntryMatchesNextForEveryShuffleModeIncludingRepeatAllWrap() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val tracks = List(30) { index -> StreamingTrack(index.toString().padStart(11, '0'),
                "Song $index", "Artist ${index % 4}", 120_000L, null) }
            for (mode in StreamingShuffleMode.entries) {
                player.setMediaItems(tracks.map { it.toMediaItem() }, 7, 0L)
                val order = StreamingShufflePlanner.order(tracks, 7, emptySet(), mode, 42L)
                player.setShuffleOrder(DefaultShuffleOrder(order, 42L))
                player.shuffleModeEnabled = mode != StreamingShuffleMode.OFF
                player.repeatMode = Player.REPEAT_MODE_OFF
                assertNext(player)
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.seekToDefaultPosition(order.last())
                assertNext(player)
            }
        } finally { player.release() }
    }

    private fun assertNext(player: ExoPlayer) {
        val ordered = StreamingQueueOrder.indices(player.currentTimeline, player.shuffleModeEnabled).map {
            player.getMediaItemAt(it).mediaMetadata.extras!!.getString(STREAMING_QUEUE_ENTRY_ID)!!
        }
        val current = player.currentMediaItem!!.mediaMetadata.extras!!.getString(STREAMING_QUEUE_ENTRY_ID)
        val displayedNext = StreamingQueueOrder.sections(ordered, current,
            player.repeatMode == Player.REPEAT_MODE_ALL).next.first()
        player.seekToNextMediaItem()
        assertEquals(displayedNext,
            player.currentMediaItem!!.mediaMetadata.extras!!.getString(STREAMING_QUEUE_ENTRY_ID))
    }
}
