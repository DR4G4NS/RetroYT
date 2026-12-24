package code.name.monkey.retromusic.streaming

import java.io.IOException

interface StreamingRepository {
    suspend fun search(query: String): List<StreamingTrack>

    /** Native Music album results; a long video recording is not an album entry. */
    suspend fun searchAlbums(query: String): List<StreamingAlbum> = emptyList()

    /** Album order is the provider's track order, independent of radio/shuffle discovery. */
    suspend fun albumTracks(album: StreamingAlbum): StreamingAlbumTracks =
        throw StreamingException(StreamingFailure.UNSUPPORTED)

    /** Continuations are opaque, short-lived handles owned by the catalogue repository. */
    suspend fun searchPage(query: String, continuation: String? = null): StreamingSearchResultsPage =
        if (continuation == null) StreamingSearchResultsPage(search(query))
        else StreamingSearchResultsPage(emptyList())

    /** Radio discovery requires provider Music provenance; never broaden into ordinary videos. */
    suspend fun searchMusicPage(query: String, continuation: String? = null): StreamingSearchResultsPage =
        StreamingSearchResultsPage(emptyList())

    /** Explicit Videos browsing keeps its own catalogue filter and continuation namespace. */
    suspend fun searchVideoPage(query: String, continuation: String? = null): StreamingSearchResultsPage =
        StreamingSearchResultsPage(emptyList())

    /** Related music is a fresh source for radio; exhausted feeds can move to a new seed. */
    suspend fun relatedTracksPage(seedId: String, continuation: String? = null): StreamingSearchResultsPage =
        StreamingSearchResultsPage(emptyList())

    /** Signed URLs are short lived. Resolve again when a download is retried. */
    suspend fun downloadFormats(videoId: String): List<StreamingDownloadFormat> = emptyList()

    /** Called from the loading thread or an interruptible prewarm worker, never the UI thread. */
    @Throws(StreamingException::class)
    fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio

    fun resolveAudioBlocking(videoId: String, quality: StreamingQuality): ResolvedStreamingAudio =
        resolveAudioBlocking(videoId)

    fun prewarmAudio(videoId: String, quality: StreamingQuality) = resolveAudioBlocking(videoId, quality)

    fun resolvePlaybackAudio(videoId: String, quality: StreamingQuality, withVideo: Boolean) =
        resolveAudioBlocking(videoId, quality)

    fun resolveVideoBlocking(videoId: String, quality: StreamingQuality): ResolvedStreamingVideo =
        throw StreamingException(StreamingFailure.UNSUPPORTED)

    fun invalidate(videoId: String)

    /** Drops one initial catalogue page so a fresh request can replace an expired continuation. */
    fun invalidateSearch(query: String) = Unit

    /** Clears bounded in-memory metadata only; personal library/queue data is retained. */
    fun clearCache() = Unit
}

data class StreamingSearchResultsPage(
    val tracks: List<StreamingTrack>,
    val nextPageToken: String? = null
)

data class ResolvedStreamingAudio(
    val url: String,
    val mimeType: String,
    val bitrateKbps: Int = 0,
    val codec: String? = null,
    val quality: StreamingQuality = StreamingQuality.MAXIMUM
)

data class ResolvedStreamingVideo(
    val videoUrl: String,
    val mimeType: String,
    val audioUrl: String? = null,
    val audioMimeType: String? = null,
    val height: Int = 0
)

data class StreamingDownloadFormat(
    val id: String,
    val url: String,
    val mimeType: String,
    val extension: String,
    val bitrateKbps: Int = 0,
    val height: Int = 0,
    val hasAudio: Boolean = true,
    val hasVideo: Boolean = false,
    val audioUrl: String? = null,
    val audioMimeType: String? = null,
    val thumbnailUrl: String? = null,
    val fps: Int = 0
)

enum class StreamingFailure { NETWORK, UNAVAILABLE, BLOCKED, UNSUPPORTED, SERVICE }

class StreamingException(
    val failure: StreamingFailure,
    cause: Throwable? = null
) : IOException("Streaming failed: ${failure.name}", cause)

internal class StreamingSearchPageExpiredException : IOException("Catalogue continuation expired")
