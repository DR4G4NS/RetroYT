package code.name.monkey.retromusic.streaming

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException

internal class StreamingRenditionChanged : IOException("Media rendition changed")
internal class StreamingUrlExpired(cause: IOException) : IOException("Media URL expired", cause)
internal class StreamingVideoFailure(cause: IOException) : IOException("Video branch failed", cause)

@OptIn(UnstableApi::class)
internal class StreamingRenditionDataSource(
    private val upstream: DataSource.Factory,
    private val cache: StreamingPlaybackCache,
    private val repository: StreamingRepository,
    private val id: String,
    private val entry: String,
    private val kind: String,
    private val withVideo: Boolean,
    private val quality: () -> StreamingQuality,
    private val foreground: () -> Boolean,
    private val offline: () -> Boolean = { false },
    private val reportAudio: (ResolvedStreamingAudio) -> Unit
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null
    private var selected: StreamingQuality? = null
    private var pinned: CachedRendition? = null
    private var refreshed = false
    private var logicalUri: Uri? = null
    private var firstByte = false
    private var startedAt = 0L
    private var totalBytes = 0L
    private var upstreamBytes = 0L

    private fun resolve(tier: StreamingQuality): Pair<CachedRendition, String> = StreamingTiming.forEntry(entry) {
        val (url, mime, bitrate, codec) = if (kind == "video") {
            val video = repository.resolveVideoBlocking(id, tier)
            ResolvedStreamingAudio(video.videoUrl, video.mimeType)
        } else if (!withVideo && !foreground()) repository.prewarmAudio(id, tier)
        else repository.resolvePlaybackAudio(id, tier, withVideo)
        val format = CachedRendition(streamingRenditionKey(id, kind, url, mime), mime, tier, bitrate, codec)
        cache.remember(id, kind, tier, format, url)
        format to url
    }

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long = branch {
        startedAt = SystemClock.elapsedRealtime()
        firstByte = true
        totalBytes = 0
        upstreamBytes = 0
        logicalUri = dataSpec.uri
        val tier = selected ?: quality()
        // The cache sees only the stable item URI. The HTTP delegate resolves a signed URI
        // when CacheDataSource actually opens a hole, including a hole after a cached prefix.
        var initialUrl: String? = null
        val format = pinned ?: cache.lookup(id, kind, tier, dataSpec.position, offline()) ?: resolve(tier).let {
            initialUrl = it.second
            it.first
        }
        pinned = format
        selected = format.quality
        val source = cache.source(kind, DataSource.Factory {
            val http = upstream.createDataSource()
            object : DataSource by http {
                override fun open(dataSpec: DataSpec): Long {
                    while (true) {
                        val url = initialUrl ?: resolve(format.quality).let { (fresh, url) ->
                            if (fresh.key != format.key) throw StreamingRenditionChanged()
                            url
                        }
                        initialUrl = null
                        val request = dataSpec.buildUpon().setUri(Uri.parse(url))
                            .setLength(streamingAudioRequestLength(url, dataSpec.position, dataSpec.length)).build()
                        val before = SystemClock.elapsedRealtime()
                        try {
                            return http.open(request).also {
                                StreamingTiming.event(entry, "$kind http_open_ms=${SystemClock.elapsedRealtime() - before}")
                            }
                        } catch (failure: HttpDataSource.InvalidResponseCodeException) {
                            if (failure.responseCode !in listOf(401, 403, 410)) throw failure
                            http.close()
                            if (refreshed) throw StreamingUrlExpired(failure)
                            refreshed = true
                            repository.invalidate(id)
                        }
                    }
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    http.read(buffer, offset, length).also { if (it > 0) upstreamBytes += it }
                // Do not let CacheDataSource persist the CDN redirect or a signed URL.
                override fun getUri() = logicalUri
            }
        })
        delegate = source
        listeners.forEach(source::addTransferListener)
        source.open(dataSpec.buildUpon().setKey(format.key)
            .setFlags(dataSpec.flags or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()).also {
            if (kind == "audio") reportAudio(ResolvedStreamingAudio("", format.mime, format.bitrate, format.codec, format.quality))
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = branch {
        checkNotNull(delegate).read(buffer, offset, length).also {
            if (it > 0) {
                totalBytes += it
                if (firstByte) {
                    firstByte = false
                    StreamingTiming.event(entry, "$kind first_byte_ms=${SystemClock.elapsedRealtime() - startedAt}")
                }
            }
        }
    }

    private inline fun <T> branch(block: () -> T): T = try {
        block()
    } catch (cancelled: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("Resolution cancelled")
    } catch (failure: IOException) {
        if (kind == "video") throw StreamingVideoFailure(failure)
        throw failure
    }

    override fun getUri() = logicalUri
    override fun getResponseHeaders() = delegate?.responseHeaders ?: emptyMap()
    override fun close() {
        try { delegate?.close() } finally {
            if (totalBytes > 0) StreamingTiming.event(entry,
                "$kind network_bytes=$upstreamBytes cache_bytes=${(totalBytes - upstreamBytes).coerceAtLeast(0)}")
            delegate = null
        }
    }
}
