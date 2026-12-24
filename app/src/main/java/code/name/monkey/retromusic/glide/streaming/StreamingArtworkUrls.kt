package code.name.monkey.retromusic.glide.streaming

import java.net.URI

internal object StreamingArtworkUrls {
    /** Resize only public image CDN patterns. Preserve signatures and unrelated/unknown URLs. */
    fun candidates(url: String?): List<String> {
        if (url.isNullOrBlank()) return emptyList()
        val uri = runCatching { URI(url) }.getOrNull() ?: return emptyList()
        if (uri.scheme != "https" || uri.userInfo != null || uri.port !in listOf(-1, 443)) return emptyList()
        val host = uri.host?.lowercase() ?: return emptyList()
        val google = host == "lh3.googleusercontent.com" || host == "yt3.googleusercontent.com" ||
            host == "yt3.ggpht.com"
        val upgraded = if (google && uri.rawQuery == null) {
            // =w120-h120-l90-rj, =s120-c and /s120/ occur in Music/account results.
            url.replace(Regex("(?<=[=/])([ws])(\\d+)(?=-|/|$)")) {
                it.groupValues[1] + (it.groupValues[2].toIntOrNull()?.coerceAtLeast(1024) ?: 1024)
            }.replace(Regex("(?<=[=-])h(\\d+)(?=-|/|$)")) {
                "h" + (it.groupValues[1].toIntOrNull()?.coerceAtLeast(1024) ?: 1024)
            }
        } else if (host in setOf("i.ytimg.com", "img.youtube.com") && uri.rawQuery == null &&
            Regex("/vi/[A-Za-z0-9_-]{11}/(?:default|mqdefault|hqdefault)\\.jpg").matches(uri.path)) {
            url.substringBeforeLast('/') + "/hq720.jpg"
        } else url
        return listOf(upgraded, url).distinct()
    }
}
