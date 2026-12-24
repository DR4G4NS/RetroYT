package code.name.monkey.retromusic.streaming.account

import android.util.AtomicFile
import java.io.File
import java.io.IOException

/** Private device-local selection only. The caller uses noBackupFilesDir; no token is written. */
internal class AccountSelectionStore(file: File) {
    private val atomic = AtomicFile(file)
    fun read(): String? = try {
        atomic.openRead().use { input ->
            val bytes = ByteArray(1_281)
            var count = 0
            while (count < bytes.size) {
                val read = input.read(bytes, count, bytes.size - count)
                if (read == -1) break
                count += read
            }
            if (count > 1_280) throw IOException("Invalid account selection")
            bytes.copyOf(count).toString(Charsets.UTF_8).takeIf(::valid)
        }
    } catch (_: java.io.FileNotFoundException) { null }

    fun write(name: String) {
        require(valid(name))
        val output = atomic.startWrite()
        try {
            output.write(name.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (failure: IOException) {
            atomic.failWrite(output)
            throw failure
        }
    }

    fun clear() { atomic.delete() }
    private fun valid(name: String) = name.isNotBlank() && name.length <= 320 && name.none(Char::isISOControl)
}
