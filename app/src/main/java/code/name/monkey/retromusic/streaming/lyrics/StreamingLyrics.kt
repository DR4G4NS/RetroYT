package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.streaming.StreamingTrack
import java.io.IOException

data class StreamingLyricLine(val timeMs: Long, val text: String)

enum class StreamingLyricsKind { SYNCED, PLAIN, INSTRUMENTAL, UNAVAILABLE }

data class StreamingLyricsResult(
    val kind: StreamingLyricsKind,
    val lines: List<StreamingLyricLine> = emptyList(),
    val plainText: String = "",
    val providerId: Long? = null
)

enum class StreamingLyricsFailure { NETWORK, SERVICE, RATE_LIMIT }

class StreamingLyricsException(
    val failure: StreamingLyricsFailure,
    cause: Throwable? = null
) : IOException("Lyrics failed: ${failure.name}", cause)

interface StreamingLyricsRepository {
    suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean = false): StreamingLyricsResult
}

interface StreamingLocalLyricsRepository {
    suspend fun lyrics(mediaUri: String, durationMs: Long, forceRefresh: Boolean = false): StreamingLyricsResult
}

internal data class LyricsIdentity(
    val title: String,
    val artist: String,
    val durationMs: Long,
    val featuredArtists: Set<String> = emptySet()
)

internal data class LrcLibRecord(
    val id: Long,
    val title: String,
    val artist: String,
    val durationSeconds: Double,
    val instrumental: Boolean,
    val plainLyrics: String?,
    val syncedLyrics: String?
)

/** The active line comes from actual LRC timestamps; there is no generated timing. */
internal fun activeLyricLine(lines: List<StreamingLyricLine>, positionMs: Long): Int {
    var low = 0
    var high = lines.lastIndex
    var active = -1
    while (low <= high) {
        val middle = (low + high) ushr 1
        if (lines[middle].timeMs <= positionMs) {
            active = middle
            low = middle + 1
        } else high = middle - 1
    }
    return active
}
