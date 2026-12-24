package code.name.monkey.retromusic.streaming

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline

/** Queue edits use occurrence IDs: two copies of a recording are distinct entries. */
internal object StreamingQueueOrder {
    data class Sections(val now: String?, val next: List<String>, val history: List<String>)

    fun sections(order: List<String>, current: String?, repeatAll: Boolean = false): Sections {
        val index = order.indexOf(current)
        return if (index < 0) Sections(null, order, emptyList())
        else if (repeatAll) Sections(current, order.drop(index + 1) + order.take(index), emptyList())
        else Sections(current, order.drop(index + 1), order.take(index).asReversed())
    }

    fun indices(timeline: Timeline, shuffle: Boolean): List<Int> {
        val order = ArrayList<Int>(timeline.windowCount)
        var index = timeline.getFirstWindowIndex(shuffle)
        while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
            order.add(index)
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
        return order
    }

    fun move(order: List<String>, entry: String, target: String): List<String>? {
        val from = order.indexOf(entry)
        val to = order.indexOf(target)
        if (from < 0 || to < 0 || from == to) return null
        return order.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun restore(order: List<String>, original: List<String>, entry: String): List<String> {
        if (entry in order) return order
        val index = original.indexOf(entry)
        if (index < 0) return order
        val positions = order.withIndex().associate { it.value to it.index }
        val after = (index + 1 until original.size).firstNotNullOfOrNull { positions[original[it]] }
        val before = (index - 1 downTo 0).firstNotNullOfOrNull { positions[original[it]] }
        val target = when {
            after != null -> after
            before != null -> before + 1
            else -> index.coerceAtMost(order.size)
        }
        return order.toMutableList().apply { add(target, entry) }
    }
}
