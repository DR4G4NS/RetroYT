package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.streaming.StreamingTrack
import java.util.Locale
import java.util.UUID

/** A persisted choice contains a stable rendition ID, never an expiring playback URL. */
data class StreamingDownloadChoice(
    val id: String,
    val sourceFormatId: String,
    val mimeType: String,
    val extension: String,
    val bitrateKbps: Int = 0,
    val height: Int = 0,
    val isVideo: Boolean = false,
    val mp3BitrateKbps: Int = 0,
    val fps: Int = 0
) {
    val isMp3: Boolean get() = mp3BitrateKbps > 0
}

data class StreamingDownloadRecord(
    val workId: UUID,
    val track: StreamingTrack,
    val choice: StreamingDownloadChoice,
    val createdAt: Long,
    val wifiOnly: Boolean,
    val uri: String? = null,
    val pendingUri: String? = null,
    val artworkUri: String? = null,
    val lyricsUri: String? = null,
    val sourceBitrateKbps: Int = 0,
    val embeddedMetadata: Boolean = false,
    val cancelled: Boolean = false,
    val finished: Boolean = false,
    val relativePath: String? = null,
    val mp3Engine: StreamingMp3Engine = StreamingMp3Engine.FIDELITY
)

data class StreamingLocalVideo(
    val uri: String,
    val title: String,
    val durationMs: Long
)

internal object StreamingDownloadFiles {
    val mp3Bitrates = listOf(64, 96, 128, 192, 256, 320)
    const val MAX_BYTES = 10L * 1024 * 1024 * 1024
    const val MAX_FILENAME_BYTES = 255
    // Space + UUID + the largest Int collision suffix, preserving the extension.
    private const val LEGACY_COLLISION_BYTES = 50
    // Android names the public Downloads directory "Download" on disk.
    const val RELATIVE_PATH = "Download/retroDownloads"

    fun estimatedBytes(durationMs: Long, choice: StreamingDownloadChoice): Long? {
        val bitrate = if (choice.isMp3) choice.mp3BitrateKbps else choice.bitrateKbps
        if (durationMs <= 0 || durationMs > 86_400_000L || bitrate <= 0) return null
        return (durationMs * bitrate / 8L).takeIf { it in 1..MAX_BYTES }
    }

    fun filename(track: StreamingTrack, choice: StreamingDownloadChoice): String {
        val title = track.title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim().trim('.').ifBlank { "RetroYT" }
        val extension = choice.extension.lowercase(Locale.ROOT)
        require(extension in setOf("mp3", "m4a", "mp4", "webm", "opus", "ogg"))
        val variant = choice.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(35)
        require(Regex("[A-Za-z0-9_-]{11}").matches(track.id))
        val suffix = " [${track.id}] $variant.$extension"
        val prefix = utf8Prefix(title, MAX_FILENAME_BYTES - LEGACY_COLLISION_BYTES - suffix.toByteArray(Charsets.UTF_8).size, 90)
        return "$prefix$suffix"
    }

    /** Filesystems cap UTF-8 bytes, not Kotlin chars; never split a surrogate pair. */
    internal fun utf8Prefix(text: String, maxBytes: Int, maxCodePoints: Int = Int.MAX_VALUE): String {
        require(maxBytes >= 0)
        val result = StringBuilder()
        var position = 0
        var bytes = 0
        var points = 0
        while (position < text.length && points < maxCodePoints) {
            val point = Character.codePointAt(text, position)
            val valid = if (point in 0xD800..0xDFFF) '_'.code else point
            val width = when { valid < 0x80 -> 1; valid < 0x800 -> 2; valid < 0x10000 -> 3; else -> 4 }
            if (bytes + width > maxBytes) break
            result.appendCodePoint(valid)
            position += Character.charCount(point)
            bytes += width
            points++
        }
        return result.toString()
    }

    internal fun legacyCollisionName(name: String, workId: String, attempt: Int): String {
        val extension = name.substringAfterLast('.', "").let { if (it.isNotEmpty()) ".$it" else "" }
        val stem = name.substringBeforeLast('.', name)
        val collision = if (attempt <= 0) "" else " [$workId${if (attempt > 1) "-$attempt" else ""}]"
        val suffix = collision + extension
        val remaining = MAX_FILENAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        require(remaining > 0)
        return utf8Prefix(stem, remaining) + suffix
    }

    fun lrcTimestamp(timeMs: Long): String {
        val positive = timeMs.coerceAtLeast(0)
        return String.format(Locale.ROOT, "[%02d:%02d.%02d]", positive / 60_000,
            positive / 1000 % 60, positive / 10 % 100)
    }

    /** A resumed response must start at the requested byte, not silently append another file. */
    fun rangeStart(contentRange: String?): Long? = range(contentRange)?.first

    fun rangeTotal(contentRange: String?): Long? {
        val text = contentRange?.trim() ?: return null
        if (Regex("bytes \\*/\\d+").matches(text)) return text.substringAfterLast('/').toLongOrNull()?.takeIf { it > 0 }
        return range(text)?.second
    }

    private fun range(text: String?): Pair<Long, Long?>? {
        val match = text?.let { Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(it.trim()) } ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull()
        if (end < start || (total != null && (total <= 0 || end >= total))) return null
        return start to total
    }
}
