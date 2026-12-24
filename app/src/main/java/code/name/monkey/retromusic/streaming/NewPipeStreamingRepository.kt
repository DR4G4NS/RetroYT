package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.URI
import java.util.concurrent.locks.ReentrantLock

/** Public catalogue and source extraction; authenticated library actions have a separate owner. */
class NewPipeStreamingRepository internal constructor(
    private val extractor: StreamingExtractor,
    private val operationTimeoutMs: Long = 45_000L,
    private val qualityProvider: () -> StreamingQuality = { StreamingQuality.MAXIMUM },
    private val online: () -> Boolean = { true },
    private val now: () -> Long
) : StreamingRepository {
    constructor() : this(NewPipeStreamingExtractor(), now = System::currentTimeMillis)
    constructor(settings: StreamingSettings) : this(
        NewPipeStreamingExtractor(settings.displayHeight, ::canDecodeStreamingVideo), qualityProvider = settings::effectiveQuality,
        online = settings::hasNetwork, now = System::currentTimeMillis
    )

    private data class AudioKey(val id: String, val quality: StreamingQuality)
    private data class CachedAudio(val audio: ResolvedStreamingAudio, val expiresAt: Long)
    private val cache = object : LinkedHashMap<AudioKey, CachedAudio>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AudioKey, CachedAudio>?): Boolean =
            size > 32
    }
    private data class CachedVideo(val video: ResolvedStreamingVideo?, val expiresAt: Long)
    private val videoCache = object : LinkedHashMap<AudioKey, CachedVideo>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AudioKey, CachedVideo>?): Boolean =
            size > 16
    }
    private data class CachedSearch(val page: StreamingSearchResultsPage, val expiresAt: Long)
    private data class SearchKey(val query: String, val musicOnly: Boolean, val videoOnly: Boolean)
    private val searchCache = object : LinkedHashMap<SearchKey, CachedSearch>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SearchKey, CachedSearch>?): Boolean =
            size > 20
    }
    // Search has no player/decryption work: a slow catalogue request must never queue audio.
    private val searchLock = ReentrantLock()
    // Radio reads per-extractor metadata without decoding stream URLs. Album pagination and
    // browsing must not consume its deadline while the playing queue is waiting for more songs.
    private val relatedLock = ReentrantLock()
    // Keep player/decryption cache access serialized and coalesce loads of the same source.
    private val resolutionGate = StreamingExtractionGate()

    override suspend fun searchAlbums(query: String): List<StreamingAlbum> {
        val normalized = StreamingSearchQuery.normalize(query)
        if (normalized.isBlank()) return emptyList()
        return extractOnIo(searchLock) { extractor.searchAlbums(normalized) }
            .mapNotNull(StreamingAlbum::validated).distinctBy { it.id }.take(20)
    }

    override suspend fun albumTracks(album: StreamingAlbum): StreamingAlbumTracks {
        val safeAlbum = album.validated() ?: throw StreamingException(StreamingFailure.UNAVAILABLE)
        return extractOnIo(searchLock) { extractor.albumTracks(safeAlbum) }
    }

    override suspend fun relatedTracksPage(seedId: String, continuation: String?): StreamingSearchResultsPage {
        if (!StreamingUrls.isVideoId(seedId)) throw StreamingException(StreamingFailure.UNAVAILABLE)
        return extractOnIo(relatedLock) { extractor.relatedTracksPage(seedId, continuation) }
            .let { page -> page.copy(tracks = page.tracks.filter { it.id != seedId }.distinctBy { it.id }) }
    }

    override suspend fun downloadFormats(videoId: String): List<StreamingDownloadFormat> {
        if (!StreamingUrls.isVideoId(videoId)) throw StreamingException(StreamingFailure.UNAVAILABLE)
        return extractOnIo(null) { extractor.downloadFormats(videoId) }.filter { format ->
            StreamingUrls.isAudioUrl(format.url) &&
                ((format.hasVideo && format.mimeType.startsWith("video/")) ||
                    (!format.hasVideo && format.mimeType.startsWith("audio/"))) &&
                (format.audioUrl == null || (StreamingUrls.isAudioUrl(format.audioUrl) &&
                    format.audioMimeType?.startsWith("audio/") == true))
        }
    }

    private suspend fun <T> extractOnIo(lock: ReentrantLock?, block: () -> T): T = try {
        withTimeout(operationTimeoutMs) {
            runInterruptible(Dispatchers.IO) {
                if (lock == null) return@runInterruptible translateFailure {
                    resolutionGate.run(operationTimeoutMs, foreground = false, block)
                }
                lock.lockInterruptibly()
                try { translateFailure { NewPipeDownloader.withDeadline(block) } }
                finally { lock.unlock() }
            }
        }
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        throw StreamingException(StreamingFailure.NETWORK, e)
    }

    override suspend fun search(query: String): List<StreamingTrack> = searchPage(query).tracks

    override suspend fun searchPage(query: String, continuation: String?): StreamingSearchResultsPage =
        searchPage(query, continuation, musicOnly = false)

    override suspend fun searchMusicPage(query: String, continuation: String?): StreamingSearchResultsPage =
        searchPage(query, continuation, musicOnly = true)

    override suspend fun searchVideoPage(query: String, continuation: String?): StreamingSearchResultsPage =
        searchPage(query, continuation, musicOnly = false, videoOnly = true)

    private suspend fun searchPage(query: String, continuation: String?, musicOnly: Boolean,
        videoOnly: Boolean = false): StreamingSearchResultsPage {
        val normalized = StreamingSearchQuery.normalize(query)
        if (normalized.isBlank()) return StreamingSearchResultsPage(emptyList())
        currentCoroutineContext().ensureActive()
        val key = SearchKey(normalized, musicOnly, videoOnly)
        if (continuation == null) cachedSearch(key)?.let { return it }
        // A pasted link fetches a stream page and therefore uses the player cache lock.
        val operationLock = if (StreamingSearchQuery.videoId(normalized) != null) null else searchLock
        return extractOnIo(operationLock) {
            if (continuation == null) cachedSearch(key)?.let { return@extractOnIo it }
            val extracted = when {
                videoOnly -> extractor.searchVideoPage(normalized, continuation)
                musicOnly -> extractor.searchMusicPage(normalized, continuation)
                else -> extractor.searchPage(normalized, continuation)
            }
            extracted.copy(tracks = extracted.tracks.distinctBy { it.id }).also { page ->
                // Empty provider responses can be transient: an explicit retry
                // must query again instead of hiding a song for three minutes.
                if (continuation == null && page.tracks.isNotEmpty()) synchronized(searchCache) {
                    searchCache[key] = CachedSearch(page, now() + 3 * 60_000L)
                }
            }
        }
    }

    override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio =
        resolveAudioBlocking(videoId, qualityProvider())

    override fun resolveAudioBlocking(videoId: String, quality: StreamingQuality) =
        resolveAudio(videoId, quality, foreground = true)

    override fun prewarmAudio(videoId: String, quality: StreamingQuality) =
        resolveAudio(videoId, quality, foreground = false)

    private fun resolveAudio(videoId: String, quality: StreamingQuality, foreground: Boolean): ResolvedStreamingAudio {
        val key = checkedKey(videoId, quality)
        cachedAudio(key)?.let { return it }
        return translateFailure {
            resolutionGate.run(operationTimeoutMs, foreground) {
                cachedAudio(key) ?: storeAudio(key, extractSource { extractor.resolve(videoId, key.quality) })
            }
        }
    }

    override fun resolvePlaybackAudio(videoId: String, quality: StreamingQuality, withVideo: Boolean): ResolvedStreamingAudio {
        if (!withVideo) return resolveAudioBlocking(videoId, quality)
        val key = checkedKey(videoId, quality)
        cachedAudio(key)?.let { return it }
        return resolvePair(key).first
    }

    override fun resolveVideoBlocking(videoId: String, quality: StreamingQuality): ResolvedStreamingVideo {
        val key = checkedKey(videoId, quality)
        cachedVideo(key)?.let { return it }
        return resolvePair(key).second ?: throw StreamingException(StreamingFailure.UNSUPPORTED)
    }

    private fun checkedKey(id: String, quality: StreamingQuality): AudioKey {
        if (!StreamingUrls.isVideoId(id)) throw StreamingException(StreamingFailure.UNAVAILABLE)
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Resolution cancelled")
        return AudioKey(id, if (quality == StreamingQuality.AUTO) qualityProvider() else quality)
    }

    private fun resolvePair(key: AudioKey): Pair<ResolvedStreamingAudio, ResolvedStreamingVideo?> = translateFailure {
        resolutionGate.run(operationTimeoutMs, foreground = true) {
            val audio = cachedAudio(key)
            val video = synchronized(videoCache) { videoCache[key]?.takeIf { it.expiresAt > now() } }
            if (audio != null && video != null) return@run audio to video.video
            val pair = extractSource { extractor.resolvePair(key.id, key.quality) }
            val savedAudio = storeAudio(key, pair.first)
            val savedVideo = pair.second?.takeIf { candidate ->
                StreamingUrls.isAudioUrl(candidate.videoUrl) && candidate.mimeType.startsWith("video/") &&
                    (candidate.audioUrl == null || (StreamingUrls.isAudioUrl(candidate.audioUrl) &&
                        candidate.audioMimeType?.startsWith("audio/") == true))
            }
            val expiry = savedVideo?.let {
                minOf(expiry(it.videoUrl, now()), it.audioUrl?.let { url -> expiry(url, now()) } ?: Long.MAX_VALUE)
            } ?: now() + 30_000L
            synchronized(videoCache) { videoCache[key] = CachedVideo(savedVideo, expiry) }
            savedAudio to savedVideo
        }
    }

    private fun <T> extractSource(operation: () -> T): T {
        if (!online()) throw StreamingException(StreamingFailure.NETWORK)
        val start = System.nanoTime()
        try { return operation() } finally { StreamingTiming.extracted(start) }
    }

    private fun storeAudio(key: AudioKey, audio: ResolvedStreamingAudio): ResolvedStreamingAudio {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Audio resolution cancelled")
        if (!StreamingUrls.isAudioUrl(audio.url) || !audio.mimeType.startsWith("audio/")) {
            throw StreamingException(StreamingFailure.UNSUPPORTED)
        }
        synchronized(cache) { cache[key] = CachedAudio(audio, expiry(audio.url, now())) }
        return audio
    }

    override fun invalidate(videoId: String) {
        synchronized(cache) { cache.keys.removeAll { it.id == videoId } }
        synchronized(videoCache) { videoCache.keys.removeAll { it.id == videoId } }
    }

    override fun invalidateSearch(query: String) {
        val normalized = StreamingSearchQuery.normalize(query)
        synchronized(searchCache) { searchCache.keys.removeAll { it.query == normalized } }
    }

    override fun clearCache() {
        synchronized(cache) { cache.clear() }
        synchronized(videoCache) { videoCache.clear() }
        synchronized(searchCache) { searchCache.clear() }
        extractor.clearSearchPages()
    }

    private fun cachedAudio(key: AudioKey): ResolvedStreamingAudio? = synchronized(cache) {
        cache[key]?.takeIf { it.expiresAt > now() }?.audio
    }

    private fun cachedVideo(key: AudioKey): ResolvedStreamingVideo? = synchronized(videoCache) {
        videoCache[key]?.takeIf { it.expiresAt > now() }?.video
    }

    private fun cachedSearch(key: SearchKey): StreamingSearchResultsPage? = synchronized(searchCache) {
        searchCache[key]?.takeIf { it.expiresAt > now() }?.page
    }

    private fun <T> translateFailure(block: () -> T): T = try {
        block()
    } catch (e: StreamingSearchPageExpiredException) {
        throw e
    } catch (e: StreamingException) {
        throw e
    } catch (e: ReCaptchaException) {
        throw StreamingException(StreamingFailure.BLOCKED, e)
    } catch (e: ContentNotAvailableException) {
        throw StreamingException(StreamingFailure.UNAVAILABLE, e)
    } catch (e: IOException) {
        throw StreamingException(StreamingFailure.NETWORK, e)
    } catch (e: ExtractionException) {
        throw StreamingException(StreamingFailure.SERVICE, e)
    }

    internal companion object {
        /** Refresh early, including on repeated seeks, instead of reusing an expired signed URL. */
        fun expiry(url: String, now: Long): Long {
            val serverExpiry = runCatching {
                URI(url).rawQuery?.split('&')?.firstOrNull { it.startsWith("expire=") }
                    ?.removePrefix("expire=")?.toLongOrNull()
                    ?.takeIf { it in 1..Long.MAX_VALUE / 1000L }?.times(1000L)
            }.getOrNull()
            return minOf(now + 10 * 60_000L, (serverExpiry ?: Long.MAX_VALUE) - 60_000L)
        }
    }
}

internal interface StreamingExtractor {
    fun search(query: String): List<StreamingTrack>
    fun searchAlbums(query: String): List<StreamingAlbum> = emptyList()
    fun albumTracks(album: StreamingAlbum): StreamingAlbumTracks =
        throw StreamingException(StreamingFailure.UNSUPPORTED)
    fun searchPage(query: String, continuation: String? = null): StreamingSearchResultsPage =
        if (continuation == null) StreamingSearchResultsPage(search(query))
        else StreamingSearchResultsPage(emptyList())
    fun searchMusicPage(query: String, continuation: String? = null): StreamingSearchResultsPage =
        StreamingSearchResultsPage(emptyList())
    fun searchVideoPage(query: String, continuation: String? = null): StreamingSearchResultsPage =
        StreamingSearchResultsPage(emptyList())
    fun clearSearchPages() = Unit
    fun resolve(videoId: String): ResolvedStreamingAudio
    fun resolve(videoId: String, quality: StreamingQuality): ResolvedStreamingAudio = resolve(videoId)
    fun relatedTracksPage(seedId: String, continuation: String?): StreamingSearchResultsPage =
        StreamingSearchResultsPage(emptyList())
    fun resolvePair(videoId: String, quality: StreamingQuality): Pair<ResolvedStreamingAudio, ResolvedStreamingVideo?> =
        resolve(videoId, quality) to resolveVideo(videoId, quality)
    fun resolveVideo(videoId: String, quality: StreamingQuality): ResolvedStreamingVideo =
        throw StreamingException(StreamingFailure.UNSUPPORTED)
    fun downloadFormats(videoId: String): List<StreamingDownloadFormat> = emptyList()
}
