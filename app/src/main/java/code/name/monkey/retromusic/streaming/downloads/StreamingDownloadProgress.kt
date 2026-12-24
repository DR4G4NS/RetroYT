package code.name.monkey.retromusic.streaming.downloads

/** Bound durable WorkManager writes by wall time, including fast local conversions. */
internal class StreamingDownloadProgress {
    private var lastStage: String? = null
    private var lastPercent = -1
    private var lastBytes: Long? = null
    private var lastUpdateNanos = 0L

    fun shouldPublish(stage: String, percent: Int, nowNanos: Long, bytes: Long? = null): Boolean {
        val changedStage = lastStage != stage
        // Large files may spend seconds at one percent; unknown lengths stay at -1.
        // Their transferred bytes and speed must still advance at a bounded cadence.
        if (!changedStage && percent == lastPercent && bytes == lastBytes) return false
        if (!changedStage && percent != 100 && nowNanos - lastUpdateNanos < INTERVAL_NS) return false
        lastStage = stage
        lastPercent = percent
        lastBytes = bytes
        lastUpdateNanos = nowNanos
        return true
    }

    companion object {
        private const val INTERVAL_NS = 600_000_000L
    }
}


/** A monotonic, smoothed rate; resumed bytes and stage changes never inflate speed. */
internal class StreamingDownloadRate {
    private var stage: String? = null
    private var lastBytes = 0L
    private var lastAt = 0L
    private var rate = 0L

    fun reset() {
        stage = null
        lastAt = 0L
        rate = 0L
    }

    fun update(stage: String, bytes: Long, nowNanos: Long): Long {
        if (stage != this.stage || bytes < lastBytes || lastAt == 0L) {
            this.stage = stage
            lastBytes = bytes
            lastAt = nowNanos
            rate = 0L
            return 0L
        }
        val elapsed = nowNanos - lastAt
        if (elapsed < 400_000_000L) return rate
        val measured = ((bytes - lastBytes).coerceAtLeast(0).toDouble() * 1_000_000_000 / elapsed)
            .toLong().coerceAtLeast(0)
        rate = if (rate == 0L) measured else (rate * 0.65 + measured * 0.35).toLong()
        lastBytes = bytes
        lastAt = nowNanos
        return rate
    }
}

/** Aggregate the two adaptive-video tracks without shared mutable stage races. */
internal class StreamingDownloadParts(private val count: Int) {
    private val done = LongArray(count)
    private val total = LongArray(count) { -1 }
    @Synchronized fun update(part: Int, bytes: Long, size: Long): Pair<Long, Long> {
        done[part] = bytes.coerceAtLeast(0)
        total[part] = size
        return done.sum() to if (total.all { it >= 0 }) total.sum() else -1L
    }
}
