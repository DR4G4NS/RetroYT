package code.name.monkey.retromusic.streaming

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

internal const val DOWNLOADED_VIDEO_SOURCE_ID = "retroyt.downloaded_video_source_id"
internal const val DOWNLOADED_VIDEO_SOURCE_ARTWORK = "retroyt.downloaded_video_source_artwork"
internal const val STREAMING_QUEUE_ENTRY_ID = "retroyt.queue_entry_id"

fun StreamingTrack.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setUri(StreamingUrls.watchUrl(id))
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setDurationMs(durationMs.takeIf { it > 0L })
            .setArtworkUri(thumbnailUrl?.takeIf(StreamingUrls::isHttps)?.let(Uri::parse))
            .setExtras(Bundle().apply {
                putString(STREAMING_ARTWORK_TRACK_ID, id)
                putString(STREAMING_QUEUE_ENTRY_ID, java.util.UUID.randomUUID().toString().replace("-", ""))
            })
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
    )
    .build()

/** Persistent metadata only. The URI used by the resolver is deliberately omitted. */
fun MediaItem.toStreamingTrack(durationMs: Long = 0L): StreamingTrack? = mediaId.takeIf(StreamingUrls::isVideoId)?.let {
    StreamingTrack(
        id = it,
        title = mediaMetadata.title?.toString().orEmpty().take(512),
        artist = mediaMetadata.artist?.toString().orEmpty().take(512),
        durationMs = durationMs.takeIf { it > 0L } ?: mediaMetadata.durationMs?.coerceAtLeast(0L) ?: 0L,
        thumbnailUrl = mediaMetadata.artworkUri?.toString()?.takeIf(StreamingUrls::isHttps)
    )
}

/** A download keeps its content URI for playback and its original recording for library actions. */
fun MediaItem.toLibraryTrack(durationMs: Long = 0L): StreamingTrack? {
    toStreamingTrack(durationMs)?.let { return it }
    if (!mediaId.startsWith("content://")) return null
    val sourceId = mediaMetadata.extras?.getString(DOWNLOADED_VIDEO_SOURCE_ID)
        ?.takeIf(StreamingUrls::isVideoId) ?: return null
    return StreamingTrack(sourceId, mediaMetadata.title?.toString().orEmpty().take(512),
        mediaMetadata.artist?.toString().orEmpty().take(512),
        durationMs.takeIf { it > 0L } ?: mediaMetadata.durationMs?.coerceAtLeast(0L) ?: 0L,
        mediaMetadata.extras?.getString(DOWNLOADED_VIDEO_SOURCE_ARTWORK)?.takeIf(StreamingUrls::isHttps))
}
