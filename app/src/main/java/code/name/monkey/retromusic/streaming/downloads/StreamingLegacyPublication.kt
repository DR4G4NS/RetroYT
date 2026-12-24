package code.name.monkey.retromusic.streaming.downloads

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties

/** Same-filesystem staging and durable inode evidence for Android 7–9 shared storage. */
internal class StreamingLegacyPublication(
    private val folder: File,
    private val workId: String,
    private val identity: (File) -> String,
    private val rename: (File, File) -> Boolean = { source, target -> source.renameTo(target) }
) {
    private val staging = File(folder, ".retroyt-" + workId)
    private val prepared = File(staging, "prepared")
    private val journal = File(staging, "publication.properties")

    suspend fun prepare(source: File, name: String): File {
        require(File(name).name == name && name !in setOf(".", ".."))
        if (!staging.isDirectory && !staging.mkdirs()) throw IOException("Cannot create media staging directory")
        val previous = read()
        previous?.let { transaction ->
            val saved = File(folder, transaction.name)
            if (matches(saved, transaction.sourceIdentity)) return saved
            if (matches(saved, transaction.reservationIdentity) && !saved.delete()) throw IOException("Cannot recover media reservation")
        }
        val sourceIdentity = if (previous != null && matches(prepared, previous.sourceIdentity)) previous.sourceIdentity else {
            source.inputStream().use { input -> FileOutputStream(prepared).use { output ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            } }
            identity(prepared)
        }
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val candidate = StreamingDownloadFiles.legacyCollisionName(name, workId, attempt)
            val target = File(folder, candidate)
            // Journal the prepared inode before claiming a public name.
            var transaction = Transaction(candidate, sourceIdentity, null)
            write(transaction)
            if (!target.createNewFile()) { attempt++; continue }
            val reservedIdentity = identity(target)
            transaction = transaction.copy(reservationIdentity = reservedIdentity)
            write(transaction)
            currentCoroutineContext().ensureActive()
            if (!matches(target, reservedIdentity)) throw IOException("Media reservation changed")
            // Only our exclusively created placeholder is replaced by the complete file.
            if (!rename(prepared, target)) throw IOException("Cannot publish prepared media")
            if (!matches(target, sourceIdentity)) throw IOException("Published media identity changed")
            return target
        }
    }

    /** Cancel/recover only files proven to belong to this exact work transaction. */
    fun abort() {
        read()?.let { transaction ->
            val target = File(folder, transaction.name)
            if (matches(target, transaction.sourceIdentity) || matches(target, transaction.reservationIdentity)) target.delete()
        }
        finish()
    }

    /** Called only after the URI has been durably committed to the download manifest. */
    fun finish() {
        if (staging.canonicalFile.parentFile == folder.canonicalFile) staging.deleteRecursively()
    }

    private data class Transaction(val name: String, val sourceIdentity: String, val reservationIdentity: String?)

    private fun matches(file: File, expected: String?): Boolean = expected != null && file.isFile &&
        runCatching { identity(file) == expected }.getOrDefault(false)

    private fun read(): Transaction? = runCatching {
        if (!journal.isFile || journal.length() > 8192) return null
        val values = Properties().apply { journal.inputStream().use { load(it) } }
        if (values.getProperty("work") != workId) return null
        val name = values.getProperty("name") ?: return null
        if (File(name).name != name || name in setOf(".", "..")) return null
        Transaction(name, values.getProperty("source") ?: return null, values.getProperty("reserved"))
    }.getOrNull()

    private fun write(transaction: Transaction) {
        val values = Properties().apply {
            setProperty("work", workId)
            setProperty("name", transaction.name)
            setProperty("source", transaction.sourceIdentity)
            transaction.reservationIdentity?.let { setProperty("reserved", it) }
        }
        val temporary = File(staging, "publication.new")
        FileOutputStream(temporary).use { output -> values.store(output, null); output.fd.sync() }
        // Android rename replaces our own journal atomically on the same filesystem.
        if (!rename(temporary, journal)) throw IOException("Cannot commit media publication journal")
    }
}

