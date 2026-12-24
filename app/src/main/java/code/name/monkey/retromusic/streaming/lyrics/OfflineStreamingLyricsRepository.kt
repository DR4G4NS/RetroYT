package code.name.monkey.retromusic.streaming.lyrics

import android.content.Context
import android.net.Uri
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadsRepository
import code.name.monkey.retromusic.streaming.downloads.StreamingOfflineMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream

/** Downloaded videos use their own LRC, even when the phone has no network connection. */
class OfflineStreamingLyricsRepository internal constructor(
    private val readText: suspend (String) -> String?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) : StreamingLocalLyricsRepository {
    constructor(context: Context, downloads: StreamingDownloadsRepository) : this(localSource(context.applicationContext, downloads))

    private data class Identity(val uri: String, val durationMs: Long)
    private val cache = object : LinkedHashMap<Identity, StreamingLyricsResult>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Identity, StreamingLyricsResult>?): Boolean = size > 64
    }

    override suspend fun lyrics(mediaUri: String, durationMs: Long, forceRefresh: Boolean): StreamingLyricsResult = withContext(dispatcher) {
        val key = Identity(mediaUri, durationMs.coerceAtLeast(0))
        if (!forceRefresh) {
            synchronized(cache) { cache[key] }?.let { return@withContext it }
        } else synchronized(cache) { cache.remove(key) }
        val text = readText(mediaUri)
        currentCoroutineContext().ensureActive()
        val result = parseOfflineLyrics(text, key.durationMs)
        // A missing sidecar can still become available after an in-progress download finishes.
        if (result.kind != StreamingLyricsKind.UNAVAILABLE) synchronized(cache) { cache[key] = result }
        result
    }

    companion object {
        private fun localSource(context: Context, downloads: StreamingDownloadsRepository): suspend (String) -> String? = { mediaUri ->
            try {
                if (Uri.parse(mediaUri).scheme != "content") null else {
                    val cached = runCatching { StreamingOfflineMetadata.lyricsForUri(context, mediaUri) }.getOrNull()
                    if (cached != null) cached.inputStream().use(::readOfflineLyrics) else {
                        val sidecar = downloads.records().firstOrNull { it.uri == mediaUri }?.lyricsUri
                        sidecar?.let { context.contentResolver.openInputStream(Uri.parse(it))?.use(::readOfflineLyrics) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** LRC files are small; never read a whole video or accept an unbounded sidecar. */
internal fun readOfflineLyrics(input: InputStream): String? {
    val reader = input.reader(Charsets.UTF_8)
    val result = StringBuilder()
    val buffer = CharArray(4096)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) return result.toString()
        if (result.length + count > 100_000) return null
        result.append(buffer, 0, count)
    }
}

internal fun parseOfflineLyrics(text: String?, durationMs: Long): StreamingLyricsResult {
    if (text.isNullOrBlank() || text.length > 100_000) return StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)
    val normalized = text.removePrefix("\uFEFF").trim()
    val lines = StreamingLrcParser.parse(normalized, durationMs)
    if (lines.isNotEmpty()) return StreamingLyricsResult(StreamingLyricsKind.SYNCED, lines,
        lines.map { it.text }.filter { it.isNotBlank() }.joinToString("\n"))
    val metadata = Regex("(?i)^\\[(?:ar|ti|al|by|re|ve|length|offset):[^]]*]$")
    val timestamps = Regex("^(?:\\[\\d{1,3}:\\d{2}(?:\\.\\d{1,3})?])+")
    val plain = normalized.lineSequence().take(1_500).map(String::trim)
        .filterNot(metadata::matches).map { it.replace(timestamps, "").trim() }.joinToString("\n").trim()
    return if (plain.isBlank()) StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)
        else StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = plain)
}
