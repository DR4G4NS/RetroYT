package code.name.monkey.retromusic.streaming.jam

import code.name.monkey.retromusic.streaming.StreamingTrack

/** Attribution follows entries, including duplicates, when the host edits through another surface. */
internal class JamQueueLedger {
    private var tracks = mutableListOf<StreamingTrack>()
    private val mutableEntries = mutableListOf<JamQueueEntry>()
    private var stableIds = mutableListOf<String?>()
    val entries: List<JamQueueEntry> get() = mutableEntries.toList()

    fun reconcile(actual: List<StreamingTrack>, host: String, name: String,
                  actualIds: List<String?> = List(actual.size) { null }): List<JamQueueEntry> {
        require(actualIds.size == actual.size)
        val byId = stableIds.indices.mapNotNull { index -> stableIds[index]?.let { it to mutableEntries[index] } }.toMap()
        val available = tracks.indices.filter { stableIds[it] == null }.groupBy { identity(tracks[it]) }
            .mapValues { (_, indices) -> ArrayDeque(indices.map { mutableEntries[it] }) }
        val used = HashSet<String>()
        val ids = actualIds.map { it?.takeIf { value -> value.matches(ENTRY_ID) && used.add(value) } }
        val next = actual.mapIndexed { index, track ->
            ids[index]?.let(byId::get) ?: available[identity(track)]?.removeFirstOrNull()
                ?: JamQueueEntry(ids[index] ?: jamToken(16), host, name)
        }
        tracks = actual.toMutableList()
        stableIds = ids.toMutableList()
        mutableEntries.clear()
        mutableEntries.addAll(next)
        return entries
    }

    fun add(track: StreamingTrack, member: String, name: String, key: String? = null) {
        tracks.add(track)
        stableIds.add(key)
        mutableEntries.add(JamQueueEntry(key ?: jamToken(16), member, name))
    }

    fun remove(index: Int) { tracks.removeAt(index); stableIds.removeAt(index); mutableEntries.removeAt(index) }
    fun move(from: Int, to: Int) {
        tracks.add(to, tracks.removeAt(from))
        stableIds.add(to, stableIds.removeAt(from))
        mutableEntries.add(to, mutableEntries.removeAt(from))
    }

    private fun identity(track: StreamingTrack) = listOf(track.id, track.title, track.artist, track.durationMs.toString())

    companion object { private val ENTRY_ID = Regex("[a-f0-9]{32}") }
}
