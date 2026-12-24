package code.name.monkey.retromusic.streaming.downloads

import java.io.File
import java.util.concurrent.locks.ReentrantLock

/** AtomicFile does not coordinate instances, including readers that recover/remove .new. */
internal object StreamingDownloadFileLocks {
    private class Entry(val lock: ReentrantLock = ReentrantLock(), var users: Int = 0)
    private val entries = HashMap<String, Entry>()

    /** Callers perform file IO off the main thread. Nested access to the same file is safe. */
    fun <T> withLock(file: File, action: () -> T): T {
        val key = file.canonicalPath
        val entry = synchronized(entries) { entries.getOrPut(key) { Entry() }.also { it.users++ } }
        entry.lock.lock()
        try { return action() }
        finally {
            entry.lock.unlock()
            synchronized(entries) {
                if (--entry.users == 0) entries.remove(key)
            }
        }
    }
}
