package code.name.monkey.retromusic.streaming

import java.util.Collections
import java.util.PriorityQueue
import java.util.Random

/** A complete queue permutation, built on a worker and reproducible from its saved seed. */
internal object StreamingShufflePlanner {
    fun order(
        tracks: List<StreamingTrack>,
        currentIndex: Int,
        recentlyPlayedIds: Set<String>,
        mode: StreamingShuffleMode,
        seed: Long,
        previousIndices: List<Int> = emptyList(),
        nextIndices: List<Int> = emptyList(),
        checkCancelled: () -> Unit = {}
    ): IntArray {
        if (tracks.isEmpty()) return intArrayOf()
        if (mode == StreamingShuffleMode.OFF) return tracks.indices.toList().toIntArray()
        val current = currentIndex.coerceIn(tracks.indices)
        val previous = previousIndices.filter { it in tracks.indices && it != current }.distinct()
        val prefix = previous + current
        val next = nextIndices.filter { it in tracks.indices && it !in prefix }.distinct()
        val anchored = prefix + next
        val excluded = anchored.toHashSet()
        val remaining = tracks.indices.filterNot(excluded::contains).toMutableList()
        val random = Random(seed)
        Collections.shuffle(remaining, random)
        // Queue occurrences stay distinct, but another occurrence of an already consumed song
        // should wait behind unheard songs even before the asynchronous history write completes.
        val recentIds = recentlyPlayedIds + anchored.map { tracks[it].id }
        val groups = LinkedHashMap<String, Bucket>()
        var freshRemaining = 0
        remaining.forEachIndexed { offset, index ->
            if (offset % 256 == 0) checkCancelled()
            val key = if (mode == StreamingShuffleMode.SMART) artistKey(tracks[index], index) else tracks[index].id
            val bucket = groups.getOrPut(key) { Bucket(key, random.nextLong()) }
            if (tracks[index].id in recentIds) bucket.recent.add(tracks[index].id, index)
            else {
                bucket.fresh.add(tracks[index].id, index)
                freshRemaining++
            }
        }
        val freshness = compareByDescending<Bucket> { it.fresh.size > 0 }
        // Random mode groups only identical recordings. With unique tracks every bucket has
        // equal weight; repeated queue occurrences are spread before they accumulate at the end.
        val priority = freshness.thenByDescending { it.tier.size }.thenBy { it.tie }
        val available = PriorityQueue(priority)
        available.addAll(groups.values)
        val result = ArrayList<Int>(tracks.size).apply { addAll(anchored) }
        val recentArtists = ArrayDeque<String>()
        anchored.takeLast(3).forEach { recentArtists.addLast(artistKey(tracks[it], it)) }
        var lastId = tracks[anchored.last()].id
        while (available.isNotEmpty()) {
            if (result.size % 256 == 0) checkCancelled()
            val first = available.remove()
            val fresh = first.fresh.size > 0
            val tierRemaining = if (fresh) freshRemaining else tracks.size - result.size
            // Consume a dominant artist often enough to avoid leaving a long run at the end.
            val urgent = first.tier.size * 2 > tierRemaining
            val blocked = if (mode == StreamingShuffleMode.SMART) {
                if (urgent) setOf(recentArtists.last()) else recentArtists.toSet()
            } else setOf(lastId)
            val held = ArrayList<Bucket>(blocked.size + 1).apply { add(first) }
            while (held.last().key in blocked && available.isNotEmpty() &&
                available.peek()?.let { (it.fresh.size > 0) == fresh } == true) {
                held.add(available.remove())
            }
            val bucket = held.firstOrNull { it.key !in blocked }
                ?: held.firstOrNull { it.key != if (mode == StreamingShuffleMode.SMART) recentArtists.last() else lastId }
                ?: first
            held.filterNot { it === bucket }.forEach(available::add)
            val next = bucket.tier.remove(lastId)
            result.add(next)
            if (fresh) freshRemaining--
            lastId = tracks[next].id
            recentArtists.addLast(artistKey(tracks[next], next))
            if (recentArtists.size > 3) recentArtists.removeFirst()
            bucket.tie = random.nextLong()
            if (bucket.size > 0) available.add(bucket)
        }
        return result.toIntArray()
    }

    /** Map real queue occurrences, never newly inserted items in Media3's interim permutation. */
    fun <T : Any> previousIndices(previousOrder: List<T>, previousCurrent: T?,
                                 queue: List<T>, currentIndex: Int): List<Int> {
        val current = queue.getOrNull(currentIndex) ?: return emptyList()
        val anchor = current.takeIf { it in previousOrder } ?: previousCurrent ?: return emptyList()
        val positions = queue.withIndex().associate { it.value to it.index }
        val prefix = previousOrder.takeWhile { it != anchor } +
            if (current !in previousOrder && anchor in previousOrder) listOf(anchor) else emptyList()
        return prefix.mapNotNull(positions::get).filter { it != currentIndex }
    }

    fun isPermutation(order: List<Int>, size: Int): Boolean = order.size == size &&
        order.all { it in 0 until size } && order.toSet().size == size

    private fun artistKey(track: StreamingTrack, index: Int): String = StreamingMusicDiscovery.artistIdentity(track)
        .ifBlank { "\u0000$index" }

    private class Bucket(val key: String, var tie: Long) {
        val fresh = Recordings()
        val recent = Recordings()
        val size: Int get() = fresh.size + recent.size
        val tier: Recordings get() = if (fresh.size > 0) fresh else recent
    }

    /** Spread duplicate recordings within an artist without rescanning long playlists. */
    private class Recordings {
        private class Recording(val id: String, val rank: Int) {
            val indices = ArrayDeque<Int>()
        }
        private val recordings = LinkedHashMap<String, Recording>()
        private var available: PriorityQueue<Recording>? = null
        var size = 0
            private set

        fun add(id: String, index: Int) {
            recordings.getOrPut(id) { Recording(id, recordings.size) }.indices.addLast(index)
            size++
        }

        fun remove(lastId: String): Int {
            val queue = available ?: PriorityQueue(compareByDescending<Recording> { it.indices.size }
                .thenBy { it.rank }).also { it.addAll(recordings.values); available = it }
            var recording = queue.remove()
            if (recording.id == lastId && queue.isNotEmpty()) {
                val alternative = queue.remove()
                queue.add(recording)
                recording = alternative
            }
            val next = recording.indices.removeFirst()
            if (recording.indices.isNotEmpty()) queue.add(recording)
            size--
            return next
        }
    }
}
