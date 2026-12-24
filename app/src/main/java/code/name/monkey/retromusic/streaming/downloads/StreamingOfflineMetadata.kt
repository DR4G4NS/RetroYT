package code.name.monkey.retromusic.streaming.downloads

import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import android.provider.MediaStore
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.streaming.StreamingUrls
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** URI-keyed fallback for formats such as WebM that cannot embed ID3/MP4 artwork or lyrics. */
object StreamingOfflineMetadata {
    private data class ArtworkIndex(val path: String, val modified: Long, val size: Long,
        val byTrack: Map<String, List<StreamingDownloadRecord>>)
    @Volatile private var artworkIndex: ArtworkIndex? = null
    /** Only files published by RetroYT can bridge a local heart to a known YouTube source. */
    fun isOwnedSong(context: Context, song: Song): Boolean =
        song.id >= 0 && song.data.isNotBlank() &&
            identity(context, song.id)?.optString("path") == song.data && File(song.data).isFile

    fun lyricsFile(context: Context, song: Song): File? {
        val identity = identity(context, song.id) ?: return null
        if (identity.optString("path") != song.data) return null
        return file(context, song.id, "lrc").takeIf { it.isFile && File(song.data).isFile }
    }

    fun artworkForPath(context: Context, path: String): File? = artworkFile(context, path).takeIf { it.isFile && File(path).isFile }

    /** Original downloads remain usable after a URL or its requested thumbnail size changes. */
    internal fun artworkForTrack(context: Context, trackId: String): File? {
        if (!StreamingUrls.isVideoId(trackId)) return null
        trackArtworkFile(context, trackId).takeIf { it.isFile }?.let { return it }
        // Lazily upgrade older manifests without scanning MediaStore during UI binding.
        val manifest = File(context.filesDir, "retroyt-downloads.json")
        val cached = artworkIndex
        val index = if (cached?.path == manifest.path && cached.modified == manifest.lastModified() &&
            cached.size == manifest.length()) cached else synchronized(this) {
            val updated = artworkIndex
            if (updated?.path == manifest.path && updated.modified == manifest.lastModified() &&
                updated.size == manifest.length()) updated else {
                val modified = manifest.lastModified()
                val size = manifest.length()
                val entries = StreamingDownloadStorage(manifest).records()
                    .filter { it.finished && !it.cancelled && it.uri != null }.groupBy { it.track.id }
                ArtworkIndex(manifest.path, modified, size, entries)
                    .also { artworkIndex = it }
            }
        }
        return index.byTrack[trackId].orEmpty().asSequence()
            .mapNotNull { it.uri?.let { uri -> artworkForUri(context, uri) } }.firstOrNull()
    }

    internal fun artworkForUri(context: Context, mediaUri: String): File? {
        val id = checkedIdentityId(context, mediaUri) ?: return null
        return file(context, id, "jpg").takeIf { it.isFile }
    }

    /** Check the current MediaStore row so a recycled ID cannot inherit another download's lyrics. */
    internal fun lyricsForUri(context: Context, mediaUri: String): File? {
        val id = checkedIdentityId(context, mediaUri) ?: return null
        return file(context, id, "lrc").takeIf { it.isFile }
    }

    private fun checkedIdentityId(context: Context, mediaUri: String): Long? = runCatching {
        val uri = Uri.parse(mediaUri)
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return null
        val id = ContentUris.parseId(uri)
        val identity = identity(context, id) ?: return null
        val path = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: return null
        id.takeIf { identity.optString("path") == path && File(path).isFile }
    }.getOrNull()

    internal fun save(context: Context, mediaUri: String, cover: File?, lyrics: File?, trackId: String? = null) =
        StreamingDownloadFileLocks.withLock(File(context.filesDir, "retroyt-offline-metadata/.publication")) {
            saveLocked(context, mediaUri, cover, lyrics, trackId)
        }

    /** Serialize the whole publication: simultaneous audio/video jobs may share a track cover. */
    private fun saveLocked(context: Context, mediaUri: String, cover: File?, lyrics: File?, trackId: String?) {
        val songId = ContentUris.parseId(Uri.parse(mediaUri))
        if (songId < 0) return
        val path = context.contentResolver.query(Uri.parse(mediaUri), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: return
        listOf("jpg" to cover, "lrc" to lyrics).forEach { (extension, source) ->
            if (source == null) return@forEach
            val destination = AtomicFile(file(context, songId, extension))
            val output = destination.startWrite()
            try {
                source.inputStream().use { it.copyTo(output) }
                destination.finishWrite(output)
            } catch (failure: Exception) {
                destination.failWrite(output)
                throw failure
            }
        }
        val identity = AtomicFile(file(context, songId, "json"))
        val output = identity.startWrite()
        try {
            output.write(JSONObject().put("path", path).toString().toByteArray(Charsets.UTF_8))
            identity.finishWrite(output)
        } catch (failure: Exception) { identity.failWrite(output); throw failure }
        cover?.let { source ->
            val destination = AtomicFile(artworkFile(context, path))
            val image = destination.startWrite()
            try {
                source.inputStream().use { it.copyTo(image) }
                destination.finishWrite(image)
            } catch (failure: Exception) { destination.failWrite(image); throw failure }
            val sourcePixels = artworkPixels(source)
            if (trackId != null && StreamingUrls.isVideoId(trackId) && sourcePixels > 0 &&
                sourcePixels >= artworkPixels(trackArtworkFile(context, trackId))) {
                val durable = AtomicFile(trackArtworkFile(context, trackId))
                val durableOutput = durable.startWrite()
                try {
                    source.inputStream().use { it.copyTo(durableOutput) }
                    durable.finishWrite(durableOutput)
                } catch (failure: Exception) { durable.failWrite(durableOutput); throw failure }
            }
        }
    }

    private fun identity(context: Context, songId: Long): JSONObject? = runCatching {
        val stored = file(context, songId, "json")
        if (!stored.isFile || stored.length() > 8192) return null
        JSONObject(stored.readText())
    }.getOrNull()

    private fun artworkFile(context: Context, path: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(context.applicationContext.filesDir, "retroyt-offline-metadata/path-$hash.jpg")
    }

    private fun file(context: Context, songId: Long, extension: String) =
        File(context.applicationContext.filesDir, "retroyt-offline-metadata/$songId.$extension")

    private fun trackArtworkFile(context: Context, trackId: String) =
        File(context.applicationContext.filesDir, "retroyt-offline-metadata/track-$trackId.jpg")

    private fun artworkPixels(file: File): Long {
        if (!file.isFile) return 0
        val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, dimensions)
        return (dimensions.outWidth.toLong() * dimensions.outHeight)
            .takeIf { dimensions.outWidth > 0 && dimensions.outHeight > 0 && it <= 32_000_000 } ?: 0
    }
}
