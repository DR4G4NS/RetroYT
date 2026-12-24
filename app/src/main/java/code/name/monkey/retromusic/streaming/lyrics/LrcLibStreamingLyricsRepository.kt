package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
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

class LrcLibStreamingLyricsRepository internal constructor(
    private val provider: StreamingLyricsProvider,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 22_000L
) : StreamingLyricsRepository {
    constructor() : this(LrcLibLyricsProvider())

    private data class Cached(val result: StreamingLyricsResult, val expiresAt: Long)
    private class Flight(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val cache = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?): Boolean = size > 64
    }
    private val flights = mutableMapOf<String, Flight>()
    private val guard = Any()

    override suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean): StreamingLyricsResult = withContext(dispatcher) {
        val identities = StreamingLyricsMetadata.identities(track)
        if (identities.isEmpty()) return@withContext StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)
        val key = identities.joinToString("|") {
            "${StreamingLyricsMetadata.fold(it.artist)}:${StreamingLyricsMetadata.fold(it.title)}:${it.durationMs}:${it.featuredArtists.sorted()}"
        }
        val previous = synchronized(guard) { cache[key] }
        val flight = synchronized(guard) { flights.getOrPut(key) { Flight() }.also { it.users++ } }
        try {
            flight.mutex.withLock {
                currentCoroutineContext().ensureActive()
                synchronized(guard) { cache[key]?.takeIf { (!forceRefresh || it !== previous) && it.expiresAt > now() }?.result }
                    ?.let { return@withLock it }
                val result = try {
                    withTimeout(timeoutMs) { lookup(identities) }
                } catch (failure: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    throw StreamingLyricsException(StreamingLyricsFailure.NETWORK, failure)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: StreamingLyricsException) {
                    throw failure
                } catch (failure: IOException) {
                    throw StreamingLyricsException(StreamingLyricsFailure.NETWORK, failure)
                }
                val ttl = if (result.kind == StreamingLyricsKind.UNAVAILABLE) 45_000L else 24 * 60 * 60_000L
                synchronized(guard) { cache[key] = Cached(result, now() + ttl) }
                result
            }
        } finally {
            synchronized(guard) {
                flight.users--
                if (flight.users == 0 && flights[key] === flight) flights.remove(key)
            }
        }
    }

    private suspend fun lookup(identities: List<LyricsIdentity>): StreamingLyricsResult {
        var plain: StreamingLyricsResult? = null
        for (identity in identities) {
            currentCoroutineContext().ensureActive()
            val direct = try {
                provider.get(identity)?.let { StreamingLyricsMatcher.select(identity, listOf(it)) }
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                return plain ?: throw failure
            }
            if (direct?.kind == StreamingLyricsKind.SYNCED || direct?.kind == StreamingLyricsKind.INSTRUMENTAL) return direct
            if (direct?.kind == StreamingLyricsKind.PLAIN) plain = direct
            val searched = try {
                StreamingLyricsMatcher.select(identity, provider.search(identity))
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                return plain ?: throw failure
            }
            if (searched?.kind == StreamingLyricsKind.SYNCED || searched?.kind == StreamingLyricsKind.INSTRUMENTAL) return searched
            if (searched?.kind == StreamingLyricsKind.PLAIN) plain = searched
            if (direct == null && searched == null) {
                // LRCLIB's artist index may miss punctuation/VEVO/featured-artist variants.
                // Broaden the query only; keep the same title, artist, version and duration checks.
                val titleSearch = try {
                    StreamingLyricsMatcher.select(identity, provider.searchTitle(identity))
                } catch (failure: IOException) {
                    currentCoroutineContext().ensureActive()
                    return plain ?: throw failure
                }
                if (titleSearch?.kind == StreamingLyricsKind.SYNCED || titleSearch?.kind == StreamingLyricsKind.INSTRUMENTAL) return titleSearch
                if (titleSearch?.kind == StreamingLyricsKind.PLAIN) plain = titleSearch
            }
        }
        return plain ?: StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)
    }
}
