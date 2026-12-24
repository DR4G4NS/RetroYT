package code.name.monkey.retromusic.streaming

/** Bounded playback window that keeps the tapped occurrence, including duplicate song IDs. */
data class StreamingQueueWindow<T>(val items: List<T>, val selectedIndex: Int)

fun <T> streamingQueueWindow(items: List<T>, selectedIndex: Int, maximum: Int = 100): StreamingQueueWindow<T>? {
    require(maximum > 0)
    if (selectedIndex !in items.indices) return null
    val start = selectedIndex.coerceAtMost((items.size - maximum).coerceAtLeast(0))
    return StreamingQueueWindow(items.drop(start).take(maximum), selectedIndex - start)
}
