package code.name.monkey.retromusic.glide.streaming

/** Physical pixels, not URL labels or encoded byte size, determine the better cover. */
internal data class StreamingArtworkResolution(val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height
    val usable: Boolean get() = width >= 32 && height >= 32 && pixels <= 32_000_000
    val needsUpgrade: Boolean get() = usable && (maxOf(width, height) < 512 || minOf(width, height) < 256)
    fun improves(other: StreamingArtworkResolution?): Boolean = usable && (other == null || pixels > other.pixels)
}
