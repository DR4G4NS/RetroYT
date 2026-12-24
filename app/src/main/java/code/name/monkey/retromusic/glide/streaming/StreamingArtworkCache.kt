package code.name.monkey.retromusic.glide.streaming

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** Small persistent image cache. All calls run on Glide's IO workers, never while binding a view. */
internal class StreamingArtworkCache(
    private val directory: File,
    private val maxBytes: Long = 128L * 1024 * 1024,
    private val maxEntries: Int = 768
) {
    @Synchronized fun read(key: String): File? {
        val file = file(key)
        val backup = File(file.path + ".backup")
        if (!file.isFile && backup.isFile) backup.renameTo(file)
        if (file.isFile && backup.isFile) backup.delete()
        return file.takeIf { it.isFile && it.length() in 1..MAX_IMAGE_BYTES }.also {
            it?.setLastModified(System.currentTimeMillis())
        }
    }

    @Synchronized fun write(key: String, bytes: ByteArray): File {
        require(bytes.size in 1..MAX_IMAGE_BYTES.toInt())
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create artwork cache")
        val file = file(key)
        val temporary = File.createTempFile("cover-", ".tmp", directory)
        val backup = File(file.path + ".backup")
        try {
            FileOutputStream(temporary).use { stream -> stream.write(bytes); stream.fd.sync() }
            if (backup.exists()) backup.delete()
            if (file.exists() && !file.renameTo(backup)) throw IOException("Cannot replace artwork cache")
            if (!temporary.renameTo(file)) {
                backup.renameTo(file)
                throw IOException("Cannot publish artwork cache")
            }
            backup.delete()
            trim(file)
            return file
        } finally { temporary.delete() }
    }

    private fun trim(retained: File) {
        // Synchronized writes make these leftovers belong to an interrupted previous process.
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith("cover-") && file.name.endsWith(".tmp")) file.delete()
            if (file.name.endsWith(".image.backup")) {
                val destination = File(file.path.removeSuffix(".backup"))
                if (destination.exists()) file.delete() else file.renameTo(destination)
            }
        }
        val entries = directory.listFiles { file -> file.name.endsWith(".image") && file.isFile }
            ?.sortedBy { it.lastModified() }.orEmpty()
        var count = entries.size
        var bytes = entries.sumOf { it.length() }
        entries.forEach { file ->
            if (file != retained && (count > maxEntries || bytes > maxBytes)) {
                val size = file.length()
                if (file.delete()) { count--; bytes -= size }
            }
        }
    }

    private fun file(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$hash.image")
    }

    companion object { const val MAX_IMAGE_BYTES = 2L * 1024 * 1024 }
}
