package code.name.monkey.retromusic.streaming.downloads

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties

/** Only completed, fsynced phase outputs are reusable after process death; partial encodes never are. */
internal class StreamingDownloadCheckpoint(private val directory: File) {
    data class Prepared(val source: File, val audio: File?, val bitrateKbps: Int)

    fun prepared(): Prepared? = read("transfer")?.let { properties ->
        val source = verifiedFile(properties, "source") ?: return null
        val audio = if (properties.getProperty("audio") != null)
            verifiedFile(properties, "audio") ?: return null else null
        Prepared(source, audio, properties.getProperty("bitrate")?.toIntOrNull() ?: 0)
    }

    fun savePrepared(value: Prepared) = write("transfer", Properties().apply {
        recordFile(this, "source", value.source)
        value.audio?.let { recordFile(this, "audio", it) }
        setProperty("bitrate", value.bitrateKbps.toString())
    })

    fun converted(): File? = read("conversion")?.let { verifiedFile(it, "result") }

    fun saveConverted(file: File) = write("conversion", Properties().apply { recordFile(this, "result", file) })

    private fun verifiedFile(properties: Properties, key: String): File? {
        val name = properties.getProperty(key) ?: return null
        if (!Regex("[a-z]+\\.(mp3|m4a|mp4|webm|opus|ogg)").matches(name)) return null
        val length = properties.getProperty("$key.bytes")?.toLongOrNull() ?: return null
        return File(directory, name).takeIf { length > 0 && it.isFile && it.length() == length }
    }

    private fun recordFile(properties: Properties, key: String, file: File) {
        require(file.canonicalFile.parentFile == directory.canonicalFile && file.length() > 0)
        FileOutputStream(file, true).use { it.fd.sync() }
        properties.setProperty(key, file.name)
        properties.setProperty("$key.bytes", file.length().toString())
    }

    private fun read(phase: String): Properties? = runCatching {
        File(directory, "$phase.complete").inputStream().use { input -> Properties().apply { load(input) } }
    }.getOrNull()

    private fun write(phase: String, properties: Properties) {
        val target = File(directory, "$phase.complete")
        val temporary = File(directory, "$phase.complete.tmp")
        FileOutputStream(temporary).use { output -> properties.store(output, null); output.fd.sync() }
        // Losing this optional checkpoint only repeats a phase; it never publishes partial bytes.
        if (target.exists() && !target.delete()) throw IOException("Cannot replace download checkpoint")
        if (!temporary.renameTo(target)) throw IOException("Cannot save download checkpoint")
    }
}
