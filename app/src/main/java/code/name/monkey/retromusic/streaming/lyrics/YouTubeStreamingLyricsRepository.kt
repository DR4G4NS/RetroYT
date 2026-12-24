package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException

/** Keep verified LRCLIB timing, then ask the account client for the actual video's lyrics. */
class YouTubeStreamingLyricsRepository(
    private val synchronizedLyrics: StreamingLyricsRepository,
    private val youtubeLyrics: suspend (videoId: String) -> String?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis
) : StreamingLyricsRepository {
    private data class Cached(val lyrics: StreamingLyricsResult, val expiresAt: Long)
    private val cache = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?): Boolean = size > 64
    }
    private val nativeGate = Mutex()

    override suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean): StreamingLyricsResult = withContext(dispatcher) {
        var primaryFailure: IOException? = null
        val primary = try {
            synchronizedLyrics.lyrics(track, forceRefresh)
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            primaryFailure = failure
            StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)
        }
        if (primary.kind != StreamingLyricsKind.UNAVAILABLE) return@withContext primary
        val native = nativeGate.withLock {
            if (!forceRefresh) cache[track.id]?.takeIf { it.expiresAt > now() }?.lyrics?.let { return@withLock it }
            val text = try {
                withTimeout(12_000L) { youtubeLyrics(track.id) }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                null
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                null
            }?.trim()?.takeIf { it.isNotEmpty() && it.length <= 100_000 }
            text?.let {
                // Native plain lyrics have no trusted timestamps, even when album lyrics exist.
                StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = it).also { result ->
                    cache[track.id] = Cached(result, now() + 24 * 60 * 60_000L)
                }
            }
        }
        native ?: primaryFailure?.let { throw it } ?: primary
    }
}
