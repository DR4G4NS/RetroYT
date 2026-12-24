package code.name.monkey.retromusic.streaming

/**
 * An extractor's seek map uses byte offsets from one rendition. Keep that rendition's
 * quality across reopens: switching it during an AUTO network handoff would seek into
 * unrelated bytes (and potentially a different codec). A new source picks the new tier.
 */
internal class StreamingSourceQuality {
    private var itemId: String? = null
    private var selected = StreamingQuality.AUTO

    fun forItem(id: String, effective: StreamingQuality): StreamingQuality {
        if (id != itemId) {
            itemId = id
            selected = effective
        }
        return selected
    }
}
