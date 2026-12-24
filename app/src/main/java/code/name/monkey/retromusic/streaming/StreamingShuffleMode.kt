package code.name.monkey.retromusic.streaming

enum class StreamingShuffleMode {
    OFF, RANDOM, SMART;

    fun next(): StreamingShuffleMode = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): StreamingShuffleMode? = entries.firstOrNull { it.name == name }
    }
}
