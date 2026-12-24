package code.name.monkey.retromusic.streaming.downloads

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import code.name.monkey.retromusic.streaming.StreamingHttpClient
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.lyrics.StreamingLyricsKind
import code.name.monkey.retromusic.streaming.lyrics.StreamingLyricsResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Request
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.AndroidArtwork
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI

internal object StreamingDownloadMetadata {
    fun lyricsText(track: StreamingTrack, result: StreamingLyricsResult?): String? = when (result?.kind) {
        StreamingLyricsKind.SYNCED -> buildString {
            fun field(text: String) = text.replace(Regex("[\\r\\n\\[\\]]"), " ").take(512)
            append("[ti:${field(track.title)}]\n[ar:${field(track.artist)}]\n")
            result.lines.forEach { line ->
                append(StreamingDownloadFiles.lrcTimestamp(line.timeMs)).append(line.text).append('\n')
            }
        }
        StreamingLyricsKind.PLAIN -> result.plainText.takeIf { it.isNotBlank() }
        else -> null
    }

    /** Artwork is bounded and decoded away from all UI/service render paths. */
    suspend fun artwork(url: String?, target: File): File? = coroutineScope {
        if (url == null || !artworkUrl(url)) return@coroutineScope null
        val call = StreamingHttpClient.extractor.newCall(Request.Builder().url(url).build())
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                if (!response.isSuccessful || !artworkUrl(response.request.url.toString())) return@coroutineScope null
                val body = response.body ?: return@coroutineScope null
                if (body.contentLength() > 8 * 1024 * 1024) return@coroutineScope null
                val bytes = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (bytes.size() + count > 8 * 1024 * 1024) return@coroutineScope null
                        bytes.write(buffer, 0, count)
                    }
                }
                val encoded = bytes.toByteArray()
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options)
                if (options.outWidth <= 0 || options.outHeight <= 0) return@coroutineScope null
                options.inSampleSize = 1
                while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1024) {
                    options.inSampleSize *= 2
                }
                options.inJustDecodeBounds = false
                val bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options) ?: return@coroutineScope null
                try {
                    target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                } finally { bitmap.recycle() }
                return@coroutineScope target
            }
        } finally { cancellation.cancel() }
    }

    /** MP3/M4A/MP4 embed portable tags; native WebM retains MediaStore metadata and sidecars. */
    suspend fun embed(file: File, track: StreamingTrack, artwork: File?, lyrics: String?): Boolean {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (file.extension.equals("mp4", ignoreCase = true)) {
            return StreamingMp4TagWriter.write(file, track, artwork, lyrics,
                checkCancellation = { context.ensureActive() })
        }
        if (file.extension !in setOf("mp3", "m4a", "mp4", "ogg", "opus")) return false
        val backup = File(file.parentFile, "untagged.${file.extension}")
        var backedUp = false
        return try {
            file.copyTo(backup, overwrite = true)
            backedUp = true
            val audio = AudioFileIO.read(file)
            val tag = audio.getTagOrCreateAndSetDefault()
            tag.setField(FieldKey.TITLE, track.title)
            tag.setField(FieldKey.ARTIST, track.artist)
            tag.setField(FieldKey.ALBUM_ARTIST, track.artist)
            // The catalogue supplies no album name; treat this as an individual single.
            tag.setField(FieldKey.ALBUM, track.title)
            tag.setField(FieldKey.COMMENT, "https://www.youtube.com/watch?v=${track.id}")
            if (lyrics != null) tag.setField(FieldKey.LYRICS, lyrics)
            if (artwork != null) tag.setField(AndroidArtwork.createArtworkFromFile(artwork))
            audio.commit()
            context.ensureActive()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (backedUp) backup.copyTo(file, overwrite = true)
            false
        } finally { backup.delete() }
    }

    private fun artworkUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        val host = uri.host ?: return false
        uri.scheme == "https" && uri.userInfo == null && listOf("ytimg.com", "ggpht.com", "googleusercontent.com")
            .any { host == it || host.endsWith(".$it") }
    }.getOrDefault(false)
}
