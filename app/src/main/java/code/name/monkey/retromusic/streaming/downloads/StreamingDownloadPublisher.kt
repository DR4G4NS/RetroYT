package code.name.monkey.retromusic.streaming.downloads

import android.Manifest
import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import androidx.core.content.ContextCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume

internal class StreamingDownloadPublisher(private val context: Context) {
    suspend fun publish(record: StreamingDownloadRecord, file: File, onPending: (String) -> Unit): String {
        val resolver = context.contentResolver
        @Suppress("DEPRECATION")
        val sharedStorage = Environment.getExternalStorageDirectory()
        if (sharedStorage.usableSpace < file.length() + 16L * 1024 * 1024) {
            throw StreamingDownloadPermanentException("Not enough storage space", "storage")
        }
        val video = record.choice.isVideo
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val name = StreamingDownloadFiles.filename(record.track, record.choice)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.TITLE, record.track.title)
            put(MediaStore.MediaColumns.MIME_TYPE, record.choice.mimeType)
            if (record.track.durationMs > 0) put("duration", record.track.durationMs)
        }
        val audioValues = ContentValues().apply {
            put(MediaStore.Audio.Media.ARTIST, record.track.artist)
            put(MediaStore.Audio.Media.ALBUM, record.track.title)
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, record.relativePath ?: StreamingDownloadFiles.RELATIVE_PATH)
            values.put(MediaStore.MediaColumns.IS_PENDING, 1)
            // Downloads accepts both music and video in the same public directory. Inserting
            // in Audio/Video can reject Download as an unsupported primary directory.
            val uri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("Cannot create media file")
            try {
                onPending(uri.toString())
                resolver.openOutputStream(uri, "w")?.use { output ->
                    file.inputStream().use { input ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            output.write(buffer, 0, size)
                        }
                    }
                } ?: throw IOException("Cannot write media file")
                currentCoroutineContext().ensureActive()
                val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                if (resolver.update(uri, published, null, null) != 1) throw IOException("Cannot finish media file")
                // MediaStore shares the row ID across collections and classifies the MIME
                // as Audio/Video, retaining local-library handoff and downloaded-song likes.
                val mediaUri = ContentUris.withAppendedId(collection, ContentUris.parseId(uri))
                if (!video) {
                    // Audio-only columns are invalid through the Downloads projection on
                    // Android 16. Apply them after classification, through the Audio URI.
                    // Portable embedded tags remain authoritative if an OEM provider
                    // refuses a metadata annotation; do not discard the completed song.
                    try { resolver.update(mediaUri, audioValues, null, null) }
                    catch (_: IllegalArgumentException) { }
                    catch (_: SecurityException) { }
                    catch (_: UnsupportedOperationException) { }
                }
                return mediaUri.toString()
            } catch (failure: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw failure
            }
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            throw StreamingDownloadPermanentException("Storage permission required", "storage")
        }
        @Suppress("DEPRECATION")
        val folder = legacyFolder(record)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create media directory")
        val transaction = legacy(record, folder)
        try {
            val target = transaction.prepare(file, name)
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, target.name)
            val uri = withTimeout(20_000) { suspendCancellableCoroutine<Uri?> { continuation ->
                MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf(record.choice.mimeType)) { _, scanned ->
                    if (continuation.isActive) continuation.resume(scanned)
                }
            } } ?: throw IOException("Cannot index downloaded media")
            onPending(uri.toString())
            if (!video) values.putAll(audioValues)
            resolver.update(uri, values, null, null)
            return uri.toString()
        } catch (failure: Exception) {
            transaction.abort()
            throw failure
        }
    }

    fun finish(record: StreamingDownloadRecord) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) legacy(record).finish()
    }

    fun abort(record: StreamingDownloadRecord) {
        record.pendingUri?.let { pending -> runCatching { context.contentResolver.delete(Uri.parse(pending), null, null) } }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            if (record.uri == null) legacy(record).abort() else legacy(record).finish()
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyFolder(record: StreamingDownloadRecord): File = if (record.relativePath != null) File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "retroDownloads")
        else File(Environment.getExternalStoragePublicDirectory(if (record.choice.isVideo) Environment.DIRECTORY_MOVIES
            else Environment.DIRECTORY_MUSIC), "RetroYT")

    @Suppress("DEPRECATION")
    private fun legacy(record: StreamingDownloadRecord, folder: File = legacyFolder(record)) = StreamingLegacyPublication(folder, record.workId.toString(), { file ->
        val stat = Os.stat(file.absolutePath)
        if (stat.st_ino <= 0) throw IOException("Media storage cannot identify owned files")
        "${stat.st_dev}:${stat.st_ino}"
    })

    suspend fun sidecar(name: String, mimeType: String, file: File): String? {
        currentCoroutineContext().ensureActive()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, StreamingDownloadFiles.RELATIVE_PATH)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                    file.inputStream().use { it.copyTo(output) }
                } ?: throw IOException("Cannot write metadata")
                context.contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null)
                return uri.toString()
            } catch (failure: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw failure
            }
        }
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "retroDownloads")
        if (!folder.isDirectory && !folder.mkdirs()) return null
        // Metadata publication must never truncate an existing file with the same name.
        val stem = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "")
        var suffix = 0
        var target: File
        do {
            target = File(folder, if (suffix == 0) name else "$stem ($suffix).$extension")
            suffix++
        } while (!target.createNewFile())
        try {
            file.inputStream().use { input -> target.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            } }
        } catch (failure: Exception) { target.delete(); throw failure }
        return null // A raw file URI is not shared with Media3 controllers.
    }
}
