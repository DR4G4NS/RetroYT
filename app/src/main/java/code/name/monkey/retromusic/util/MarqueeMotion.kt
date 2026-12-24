package code.name.monkey.retromusic.util

/** Advance a repeating text strip without a pause, reversal or visible end-of-cycle reset. */
internal fun advanceMarqueeOffset(
    offsetPx: Double,
    elapsedNanos: Long,
    speedPxPerSecond: Double,
    cyclePx: Double
): Double {
    if (!cyclePx.isFinite() || cyclePx <= 0.0) return 0.0
    val current = if (offsetPx.isFinite()) ((offsetPx % cyclePx) + cyclePx) % cyclePx else 0.0
    if (!speedPxPerSecond.isFinite() || speedPxPerSecond <= 0.0) return current
    // A blocked UI frame must not make the title jump across the viewport on resume.
    val seconds = elapsedNanos.coerceIn(0L, 100_000_000L) / 1_000_000_000.0
    return (current + seconds * speedPxPerSecond) % cyclePx
}
