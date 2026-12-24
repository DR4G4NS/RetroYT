package code.name.monkey.retromusic.streaming

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import java.io.File
import java.io.IOException
import java.net.URI

/** One application-owned cache: service recreation cannot open a second lock on its directory. */
@OptIn(UnstableApi::class)
class StreamingPlaybackCache(context: Context) {
    private val app = context.applicationContext
    private var cache: SimpleCache? = null
    private var unavailable = false

    private data class Slot(val id: String, val kind: String, val quality: StreamingQuality)
    private val index = HashMap<Slot, String>()
    private val writers = mutableSetOf<GuardedSink>()
    private var pruneAt = 256
    private var generation = 0L

    @Synchronized private fun get(): SimpleCache? {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Media cache must initialize on the loader" }
        if (unavailable) return null
        cache?.let { return it }
        var created: SimpleCache? = null
        return try {
            val store = SimpleCache(File(app.cacheDir, "retroyt-media-v1"),
                PlaybackEvictor(), StandaloneDatabaseProvider(app))
            created = store
            store.checkInitialization()
            // SimpleCache persists both the format metadata and the span index. Rebuild this
            // small lookup once per process, including resources from earlier installations.
            val newest = HashMap<Slot, Long>()
            for (key in store.keys) {
                val parts = key.split(':')
                if (parts.size != 4 || parts[0] != "retroyt-v1") continue
                val metadata = store.getContentMetadata(key)
                if (metadata.contains(URL) || ContentMetadata.getRedirectedUri(metadata) != null) {
                    val clean = ContentMetadataMutations().remove(URL)
                    val length = metadata.get("custom_retroyt_length", -1L)
                    if (length > 0 && ContentMetadata.getContentLength(metadata) < 0)
                        ContentMetadataMutations.setContentLength(clean, length)
                    ContentMetadataMutations.setRedirectedUri(clean, null)
                    store.applyContentMetadataMutations(key, clean)
                }
                for (quality in StreamingQuality.entries) {
                    if (metadata.get(QUALITY, 0L) and (1L shl quality.ordinal) == 0L) continue
                    val slot = Slot(parts[2], parts[1], quality)
                    val stamp = metadata.get(CREATED, 0L)
                    if (stamp >= (newest[slot] ?: -1L)) {
                        index[slot] = key
                        newest[slot] = stamp
                    }
                }
            }
            store.also { cache = it }
        } catch (_: IOException) {
            created?.release()
            unavailable = true
            null
        } catch (_: IllegalStateException) {
            created?.release()
            unavailable = true
            null
        }
    }

    @Synchronized internal fun lookup(id: String, kind: String, quality: StreamingQuality,
                                       position: Long, offline: Boolean = false): CachedRendition? {
        val store = get() ?: return null
        // AUTO can choose a different tier when airplane mode removes the default network.
        // Prefer a complete local rendition over a partial prefix at the requested quality.
        val tiers = if (offline) listOf(quality) + StreamingQuality.entries.filter { it != quality }
            else listOf(quality)
        var partial: CachedRendition? = null
        for (tier in tiers) {
            val key = index[Slot(id, kind, tier)] ?: continue
            if (!store.isCached(key, position, 1)) continue
            val metadata = store.getContentMetadata(key)
            val mime = metadata.get(MIME, "").orEmpty()
            if (!mime.startsWith("$kind/")) continue
            val format = CachedRendition(key, mime, tier, metadata.get(BITRATE, 0L).toInt(),
                metadata.get(CODEC, "").orEmpty().ifEmpty { null })
            val length = ContentMetadata.getContentLength(metadata)
            if (!offline || (length > position && store.isCached(key, position, length - position))) return format
            if (partial == null) partial = format
        }
        return partial
    }

    @Synchronized internal fun remember(id: String, kind: String, quality: StreamingQuality,
                                         format: CachedRendition, url: String) {
        val store = get() ?: return
        val slot = Slot(id, kind, quality)
        val previous = store.getContentMetadata(format.key)
        val mask = previous.get(QUALITY, 0L) or (1L shl quality.ordinal)
        if (index[slot] == format.key && previous.get(QUALITY, 0L) == mask) return
        val length = runCatching { URI(url).rawQuery.orEmpty().split('&')
            .firstOrNull { it.startsWith("clen=") }?.substringAfter('=')?.toLongOrNull()
        }.getOrNull()?.takeIf { it > 0 }
        val mutations = ContentMetadataMutations().set(MIME, format.mime)
            .set(CODEC, format.codec.orEmpty()).set(BITRATE, format.bitrate.toLong())
            .set(QUALITY, mask).set(CREATED, System.currentTimeMillis())
        if (length != null) ContentMetadataMutations.setContentLength(mutations, length)
        try {
            store.applyContentMetadataMutations(format.key, mutations)
            index[slot] = format.key
            if (index.size >= pruneAt) {
                val live = store.keys
                index.entries.removeAll { it.value !in live }
                pruneAt = index.size + 256
            }
        } catch (_: Cache.CacheException) { /* Media playback can continue without disk writes. */ }
    }

    @Synchronized internal fun source(kind: String, upstream: DataSource.Factory): DataSource {
        val store = get() ?: return upstream.createDataSource()
        val size = if (kind == "video") 2 * 1024 * 1024L else 256 * 1024L
        val sinks = CacheDataSink.Factory().setCache(store).setFragmentSize(size)
        val openedGeneration = generation
        return streamingPlaybackCacheSourceFactory(store, upstream).setCacheWriteDataSinkFactory {
            GuardedSink(sinks.createDataSink(), openedGeneration)
        }.createDataSource()
    }

    // Finish and evict even the current fragment. Older opens can continue delivering bytes
    // to the decoder, but cannot recreate a cleared span on their next write or close.
    private inner class GuardedSink(val sink: DataSink, val openedGeneration: Long) : DataSink {
        override fun open(dataSpec: DataSpec) = synchronized(this@StreamingPlaybackCache) {
            if (generation == openedGeneration) {
                writers.add(this)
                sink.open(dataSpec)
            }
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) = synchronized(this@StreamingPlaybackCache) {
            if (this in writers) sink.write(buffer, offset, length)
        }
        override fun close() = synchronized(this@StreamingPlaybackCache) {
            if (writers.remove(this)) sink.close()
        }
    }

    @Synchronized fun clear(): Boolean {
        generation++
        var closed = true
        for (writer in writers.toList()) try { writer.close() } catch (_: IOException) { closed = false }
        index.clear()
        return clearStreamingPlaybackCache(::get) && closed
    }

    private companion object {
        const val URL = "custom_retroyt_url"
        const val MIME = "custom_retroyt_mime"
        const val CODEC = "custom_retroyt_codec"
        const val BITRATE = "custom_retroyt_bitrate"
        const val QUALITY = "custom_retroyt_quality"
        const val CREATED = "custom_retroyt_created"
    }
}

internal data class CachedRendition(val key: String, val mime: String, val quality: StreamingQuality,
    val bitrate: Int = 0, val codec: String? = null)

@OptIn(UnstableApi::class)
private class PlaybackEvictor : CacheEvictor {
    private val audio = LeastRecentlyUsedCacheEvictor(128L * 1024 * 1024)
    private val video = LeastRecentlyUsedCacheEvictor(64L * 1024 * 1024)
    private fun pool(key: String) = if (key.startsWith("retroyt-v1:video:")) video else audio
    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() = Unit
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) =
        pool(key).onStartFile(cache, key, position, length)
    override fun onSpanAdded(cache: Cache, span: CacheSpan) = pool(span.key).onSpanAdded(cache, span)
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) = pool(span.key).onSpanRemoved(cache, span)
    override fun onSpanTouched(cache: Cache, old: CacheSpan, fresh: CacheSpan) =
        pool(old.key).onSpanTouched(cache, old, fresh)
}

@OptIn(UnstableApi::class)
internal fun streamingPlaybackCacheSourceFactory(cache: Cache, upstream: DataSource.Factory): CacheDataSource.Factory =
    CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
        // CacheDataSource only supplies its cache to the default sink. A custom sink must be
        // bound explicitly, otherwise its real constructor fails before a loader can open.
        .setCacheWriteDataSinkFactory(CacheDataSink.Factory().setCache(cache).setFragmentSize(256 * 1024L))
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

@OptIn(UnstableApi::class)
internal fun clearStreamingPlaybackCache(openCache: () -> Cache?): Boolean {
    val store = openCache() ?: return false
    var cleared = true
    for (key in store.keys.toList()) {
        try {
            val files = store.getCachedSpans(key).mapNotNull { it.file }
            store.removeResource(key)
            // SimpleCache ignores File.delete's result, so an empty index alone does not
            // prove that disk space was freed. Verify only the spans we just removed.
            if (files.any(File::exists)) cleared = false
        } catch (_: IllegalStateException) { cleared = false }
        catch (_: SecurityException) { cleared = false }
    }
    return cleared
}
