package code.name.monkey.retromusic.streaming

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StreamingVideoSourceRetentionTest {
    @Test fun replacingCurrentRenditionRetainsOtherOccurrencesShuffleAndCursor() {
        val service = StreamingPlaybackService()
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val duplicate = StreamingTrack("abcdefghijk", "Track", "Artist", 120_000L, null)
            val items = List(4) { duplicate.toMediaItem() }
            player.setMediaItems(items, 1, 42_000L)
            player.shuffleModeEnabled = true
            player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
                intArrayOf(3, 1, 0, 2), 123L))
            val order = StreamingQueueOrder.indices(player.currentTimeline, true)
            fun windows() = items.indices.map { player.currentTimeline.getWindow(it, Timeline.Window()).uid }
            val before = windows()
            val type = StreamingPlaybackService::class.java
            type.getDeclaredField("player").apply { isAccessible = true }.set(service, player)
            type.getDeclaredField("shuffleMode").apply { isAccessible = true }.set(service, StreamingShuffleMode.RANDOM)
            type.getDeclaredMethod("reopenPlaybackSources").apply { isAccessible = true }.invoke(service)
            assertEquals(items.size, player.mediaItemCount)
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(42_000L, player.currentPosition)
            assertEquals(order, StreamingQueueOrder.indices(player.currentTimeline, true))
            val after = windows()
            assertNotEquals(before[1], after[1])
            for (index in listOf(0, 2, 3)) assertEquals(before[index], after[index])
        } finally { player.release() }
    }

    @Test fun revisitingCoverLyricsAndPreparedVideoKeepsTheAudioTimelineAndPosition() {
        val service = StreamingPlaybackService()
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val item = StreamingTrack("abcdefghijk", "Track", "Artist", 120_000L, null).toMediaItem()
            player.setMediaItem(item, 42_000L)
            StreamingPlaybackService::class.java.getDeclaredField("player").apply {
                isAccessible = true
                set(service, player)
            }
            @Suppress("UNCHECKED_CAST")
            val preparedVideoEntries = StreamingPlaybackService::class.java.getDeclaredField("videoSourceEntries").run {
                isAccessible = true
                get(service) as MutableSet<String>
            }
            preparedVideoEntries.add(item.mediaMetadata.extras!!.getString(STREAMING_QUEUE_ENTRY_ID)!!)
            val window = player.currentTimeline.getWindow(0, Timeline.Window()).uid
            val toggle = StreamingPlaybackService::class.java.getDeclaredMethod("applyVideoEnabled", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
            for (enabled in listOf(true, false, true, false)) {
                toggle.invoke(service, enabled)
                assertEquals(window, player.currentTimeline.getWindow(0, Timeline.Window()).uid)
                assertEquals(42_000L, player.currentPosition)
                assertEquals(!enabled, player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO))
            }
        } finally { player.release() }
    }
}
