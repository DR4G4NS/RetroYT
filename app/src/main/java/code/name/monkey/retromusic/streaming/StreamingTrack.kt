package code.name.monkey.retromusic.streaming

import java.net.URI

/** Stable catalogue metadata. Expiring playback URLs never leave the repository. */
data class StreamingTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val thumbnailUrl: String?
)

internal object StreamingUrls {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")

    fun isVideoId(id: String): Boolean = videoId.matches(id)

    fun watchUrl(id: String): String {
        require(isVideoId(id)) { "Invalid YouTube video identifier" }
        return "https://www.youtube.com/watch?v=$id"
    }

    fun isHttps(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
    }.getOrDefault(false)

    fun isAudioUrl(url: String): Boolean = runCatching {
        val uri = URI(url)
        isHttps(url) && (uri.host == "googlevideo.com" || uri.host.endsWith(".googlevideo.com"))
    }.getOrDefault(false)

    fun idFromWatchUrl(url: String): String? = runCatching {
        val uri = URI(url)
        if (uri.scheme != "https" || uri.host != "www.youtube.com" || uri.path != "/watch") {
            return null
        }
        uri.rawQuery?.split('&')?.singleOrNull { it.startsWith("v=") }
            ?.removePrefix("v=")?.takeIf(::isVideoId)
    }.getOrNull()

    fun durationMillis(seconds: Long): Long = when {
        seconds <= 0 -> 0L
        seconds > Long.MAX_VALUE / 1000L -> Long.MAX_VALUE
        else -> seconds * 1000L
    }
}
