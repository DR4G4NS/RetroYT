package code.name.monkey.retromusic.streaming

import java.util.UUID

/** Keeps provider pagination data in memory behind bounded, query-specific handles. */
internal class StreamingSearchContinuationStore<T>(
    private val capacity: Int = 64,
    private val ttlMs: Long = 10 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis
) {
    private data class Entry<T>(val query: String, val value: T, val expiresAt: Long)
    private val entries = LinkedHashMap<String, Entry<T>>(16, 0.75f, true)

    @Synchronized fun put(query: String, value: T): String {
        val time = now()
        entries.entries.removeAll { it.value.expiresAt <= time }
        val handle = UUID.randomUUID().toString()
        entries[handle] = Entry(query, value, time + ttlMs)
        while (entries.size > capacity) entries.remove(entries.keys.first())
        return handle
    }

    @Synchronized fun get(handle: String, query: String): T? {
        val entry = entries[handle] ?: return null
        if (entry.expiresAt <= now()) {
            entries.remove(handle)
            return null
        }
        return entry.value.takeIf { entry.query == query }
    }

    @Synchronized fun clear() = entries.clear()

    @Synchronized fun remove(handle: String) = entries.remove(handle).let { Unit }
}
