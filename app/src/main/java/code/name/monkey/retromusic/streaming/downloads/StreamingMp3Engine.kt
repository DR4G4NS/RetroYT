package code.name.monkey.retromusic.streaming.downloads

/** Stable persisted values: old installations and download jobs keep fidelity by default. */
enum class StreamingMp3Engine {
    FIDELITY, FAST;

    companion object {
        fun fromName(value: String?): StreamingMp3Engine = entries.firstOrNull { it.name == value } ?: FIDELITY
    }
}
