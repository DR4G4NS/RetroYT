package code.name.monkey.retromusic.streaming

import java.net.URI
import java.net.URLDecoder
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

internal data class StreamingBufferProfile(val forwardMs: Int, val startMs: Int, val rebufferMs: Int,
    val video: Boolean = false)

internal fun streamingBufferProfile(metered: Boolean, saving: Boolean, video: Boolean = false) = when {
    video -> StreamingBufferProfile(if (saving) 10_000 else if (metered) 15_000 else 24_000,
        1_000, 2_500, video = true)
    saving -> StreamingBufferProfile(30_000, 800, 4_000)
    metered -> StreamingBufferProfile(45_000, 800, 4_000)
    else -> StreamingBufferProfile(90_000, 800, 4_000)
}

/** A known complete remainder enables a single CDN Range request. Never cap an unknown or
 * larger resource to a prefix: ProgressiveMediaSource would mistake that prefix for EOF. */
internal fun streamingAudioRequestLength(url: String, position: Long, requestedLength: Long): Long {
    if (requestedLength != -1L || position < 0 || !StreamingUrls.isAudioUrl(url)) return requestedLength
    val length = runCatching {
        URI(url).rawQuery.orEmpty().split('&').mapNotNull { parameter ->
            val pair = parameter.split('=', limit = 2)
            if (URLDecoder.decode(pair[0], "UTF-8") != "clen") null
            else URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
        }.singleOrNull()?.takeIf { it.matches(Regex("[0-9]{1,20}")) }
            ?.toLongOrNull()?.takeIf { it in 1..10L * 1024 * 1024 * 1024 }
    }.getOrNull() ?: return requestedLength
    if (position >= length) return requestedLength
    val remaining = length - position
    return remaining.takeIf { it <= 8L * 1024 * 1024 } ?: requestedLength
}

/** A reload may replace a URL signature, but byte ranges must remain in the same rendition. */
internal fun streamingRenditionKey(videoId: String, kind: String, url: String, mimeType: String): String {
    val query = runCatching { URI(url).rawQuery.orEmpty().split('&').associate {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    } }.getOrDefault(emptyMap())
    val itag = query["itag"]?.takeIf { it.matches(Regex("[0-9]{1,6}")) }
    val lastModified = query["lmt"]?.takeIf { it.matches(Regex("[0-9]{1,24}")) }
    val length = query["clen"]?.takeIf { it.matches(Regex("[0-9]{1,24}")) }
    // Missing source identity is deliberately URL-specific: guessing would combine different
    // containers/encodes under one cache key and corrupt a resumed decoder.
    val identity = if (itag != null && lastModified != null && length != null)
        "$mimeType|$itag|$lastModified|$length" else "$mimeType|$url"
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "retroyt-v1:$kind:$videoId:$digest"
}

internal fun lowerStreamingQuality(quality: StreamingQuality) = when (quality) {
    StreamingQuality.AUTO, StreamingQuality.MAXIMUM -> StreamingQuality.HIGH
    StreamingQuality.HIGH -> StreamingQuality.DATA_SAVER
    StreamingQuality.DATA_SAVER -> null
}

internal fun capStreamingQuality(quality: StreamingQuality, cap: StreamingQuality?): StreamingQuality {
    fun rank(value: StreamingQuality) = when (value) {
        StreamingQuality.DATA_SAVER -> 0
        StreamingQuality.HIGH -> 1
        StreamingQuality.MAXIMUM, StreamingQuality.AUTO -> 2
    }
    return if (cap != null && rank(cap) < rank(quality)) cap else quality
}

internal fun streamingRetryDelayMs(errorCount: Int): Long? = if (errorCount !in 1..6) null
    else (500L shl (errorCount - 1)).coerceAtMost(8_000L)

internal fun isStreamingNetworkFailure(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(12).any { cause ->
        (cause is StreamingException && cause.failure in
            listOf(StreamingFailure.NETWORK, StreamingFailure.SERVICE)) ||
            cause is ConnectException || cause is SocketTimeoutException || cause is UnknownHostException
    }

/** Downgrade only AUTO, after playback has proven a repeated or sustained actual rebuffer. */
internal fun streamingRebufferQuality(
    selected: StreamingQuality, effective: StreamingQuality, hasPlayed: Boolean,
    bufferingMs: Long, recentRebuffers: Int
): StreamingQuality? = if (selected == StreamingQuality.AUTO && hasPlayed &&
    (bufferingMs >= 8_000L || (recentRebuffers >= 2 && bufferingMs >= 4_000L)))
    lowerStreamingQuality(effective) else null
