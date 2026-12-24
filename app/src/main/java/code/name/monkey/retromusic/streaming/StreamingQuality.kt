package code.name.monkey.retromusic.streaming

/** Targets select a real source rendition; audio is never transcoded or presented as lossless. */
enum class StreamingQuality(val targetBitrateKbps: Int?, val maxVideoHeight: Int?) {
    AUTO(null, null),
    MAXIMUM(null, null),
    HIGH(128, 720),
    DATA_SAVER(48, 240);

    fun effective(isMetered: Boolean): StreamingQuality = when (this) {
        AUTO -> if (isMetered) HIGH else MAXIMUM
        else -> this
    }

    companion object {
        fun fromName(value: String?): StreamingQuality? = entries.firstOrNull { it.name == value }
    }
}
