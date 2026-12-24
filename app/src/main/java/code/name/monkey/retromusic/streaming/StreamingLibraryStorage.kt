package code.name.monkey.retromusic.streaming

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal interface StreamingLibraryStorage {
    fun read(): String?
    fun write(encoded: String)
    fun preserveCorruptAndReadPrevious(): String? = null
}

/**
 * Same-directory rename transaction for Android's private files directory (also JVM-testable).
 * The previous file survives in .bak until the fsynced replacement commits. An interrupted
 * transaction restores that previous file on next load; a .new file alone is never trusted.
 * The repository serializes access, including recovery, on Dispatchers.IO.
 */
internal class AtomicStreamingLibraryStorage(private val file: File) : StreamingLibraryStorage {
    private val temporary = File(file.path + ".new")
    private val backup = File(file.path + ".bak")
    private val previous = File(file.path + ".previous")

    override fun read(): String? {
        recoverBackup()
        return readBounded(file)
    }

    private fun readBounded(source: File): String? {
        if (!source.exists()) return null
        if (source.length() > StreamingLibraryLimits.FILE_BYTES) {
            throw IOException("Streaming library exceeds the maximum size")
        }
        return source.inputStream().use { input ->
            val bytes = input.readBytes()
            if (bytes.size > StreamingLibraryLimits.FILE_BYTES) {
                throw IOException("Streaming library exceeds the maximum size")
            }
            bytes.toString(Charsets.UTF_8)
        }
    }

    override fun preserveCorruptAndReadPrevious(): String? {
        if (file.exists()) {
            val preserved = File(file.path + ".corrupt-" + System.nanoTime())
            if (!file.renameTo(preserved)) throw IOException("Cannot preserve the damaged streaming library")
        }
        // Renaming the recovery copy also works when the disk has no space for a copy.
        if (previous.exists() && !previous.renameTo(file)) {
            throw IOException("Cannot restore the streaming library recovery copy")
        }
        return readBounded(file)
    }

    override fun write(encoded: String) {
        val bytes = encoded.toByteArray(Charsets.UTF_8)
        if (bytes.size > StreamingLibraryLimits.FILE_BYTES) {
            throw IOException("Streaming library exceeds the maximum size")
        }
        val parent = file.absoluteFile.parentFile
        if (parent == null || (!parent.isDirectory && !parent.mkdirs())) {
            throw IOException("Cannot create the streaming library directory")
        }
        recoverBackup()
        var movedOriginal = false
        var installedReplacement = false
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (file.exists()) {
                if (!file.renameTo(backup)) throw IOException("Cannot back up the streaming library")
                movedOriginal = true
            }
            if (!temporary.renameTo(file)) throw IOException("Cannot replace the streaming library")
            installedReplacement = true
            if (movedOriginal) {
                if ((previous.exists() && !previous.delete()) || !backup.renameTo(previous)) {
                    throw IOException("Cannot commit the streaming library recovery copy")
                }
            }
        } catch (failure: IOException) {
            // Keep .bak in place if rollback itself fails; read() will retry the recovery.
            if (movedOriginal && backup.exists()) {
                if (!file.exists() || file.delete()) backup.renameTo(file)
            } else if (installedReplacement) {
                file.delete()
            }
            throw failure
        } finally {
            temporary.delete()
        }
    }

    private fun recoverBackup() {
        if (!backup.exists()) return
        if (file.exists() && !file.delete()) {
            throw IOException("Cannot recover the streaming library")
        }
        if (!backup.renameTo(file)) throw IOException("Cannot recover the streaming library backup")
    }
}
