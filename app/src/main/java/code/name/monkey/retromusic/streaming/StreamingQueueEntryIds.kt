package code.name.monkey.retromusic.streaming

import java.util.UUID

/** Per-occurrence identity only; this is never an authorization credential or a persisted URL. */
internal object StreamingQueueEntryIds {
    private val valid = Regex("[a-f0-9]{32}")

    fun assign(requested: List<String?>, reserved: Set<String> = emptySet(),
               nextId: () -> String = { UUID.randomUUID().toString().replace("-", "") }): List<String> {
        val used = reserved.toMutableSet()
        return requested.map { existing ->
            existing?.takeIf { it.matches(valid) && used.add(it) } ?: run {
                var generated: String
                do { generated = nextId().also { require(it.matches(valid)) } } while (!used.add(generated))
                generated
            }
        }
    }
}
