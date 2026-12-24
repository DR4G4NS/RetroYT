package code.name.monkey.retromusic.streaming

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** Retains resumption state while the other player owns the system media card. */
internal data class StreamingPlaybackHandoff(
    val items: List<MediaItem>,
    val index: Int,
    val positionMs: Long,
    val saved: StreamingPlaybackSnapshot?
) {
    companion object {
        fun capture(player: Player, saved: StreamingPlaybackSnapshot?): StreamingPlaybackHandoff? {
            if (player.mediaItemCount == 0) return null
            return StreamingPlaybackHandoff(
                (0 until player.mediaItemCount).map(player::getMediaItemAt),
                player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1),
                player.currentPosition.coerceAtLeast(0L), saved)
        }

        fun withdraw(player: Player) {
            player.pause()
            player.stop()
            // Media3 1.6 keeps notifications for idle players with a timeline. An empty
            // timeline removes both the notification and stale system metadata.
            player.clearMediaItems()
        }
    }
}
