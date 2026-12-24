package code.name.monkey.retromusic.streaming.downloads

import android.content.Context
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingUrls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/** Maps an explicit local favorite decision to its owned download, without guessing a source. */
class StreamingLocalFavoriteBridge internal constructor(
    private val readDownloads: suspend () -> List<StreamingDownloadRecord>,
    private val ownsFile: (Song) -> Boolean,
    private val library: StreamingLibraryRepository
) {
    constructor(context: Context, downloads: StreamingDownloadsRepository,
        library: StreamingLibraryRepository) : this(
        downloads::records,
        { song -> StreamingOfflineMetadata.isOwnedSong(context.applicationContext, song) },
        library
    )

    suspend fun trackForSong(song: Song): StreamingTrack? = withContext(Dispatchers.IO) {
        if (song.id < 0) return@withContext null
        val records = try { readDownloads() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return@withContext null }
        val track = downloadedAudioTrack(song.id, records) ?: return@withContext null
        track.takeIf { ownsFile(song) }
    }

    suspend fun setFavorite(track: StreamingTrack, favorite: Boolean) {
        // The local player commits its heart and durable intent without waiting for network/auth.
        library.setFavorite(track, favorite, syncImmediately = false)
    }
}

internal fun downloadedAudioTrack(songId: Long, records: List<StreamingDownloadRecord>): StreamingTrack? {
    if (songId < 0) return null
    val matches = records.asSequence().filter { it.finished }.take(500)
        .filter { !it.cancelled && !it.choice.isVideo &&
            StreamingUrls.isVideoId(it.track.id) && downloadAudioId(it.uri) == songId }
        .map { it.track }.distinctBy { it.id }.take(2).toList()
    // Conflicting records for a reused row must never send a like to the wrong video.
    return matches.singleOrNull()
}

private fun downloadAudioId(value: String?): Long? {
    val uri = value?.let { runCatching { URI(it) }.getOrNull() } ?: return null
    if (uri.scheme != "content" || uri.rawAuthority != "media" ||
        uri.rawQuery != null || uri.rawFragment != null) return null
    val path = audioPath.matchEntire(uri.rawPath ?: return null) ?: return null
    return path.groupValues[1].toLongOrNull()
}

private val audioPath = Regex("/(?:external|external_primary)/audio/media/([0-9]+)")
