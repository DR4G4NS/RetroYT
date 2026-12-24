package code.name.monkey.retromusic.helper

/** A playback position suitable for displaying, including an unprepared or disconnected player. */
class PlaybackProgress private constructor(
    val positionMillis: Int,
    val durationMillis: Int,
) {
    val canSeek: Boolean get() = durationMillis > 0

    // Material Slider requires valueTo > valueFrom even when disabled.
    val sliderMaximum: Float get() = durationMillis.coerceAtLeast(1).toFloat()

    companion object {
        fun durationFromPlayer(durationMillis: Long): Int = if (durationMillis < 0) {
            -1
        } else durationMillis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        fun positionFromPlayer(positionMillis: Long): Int =
            positionMillis.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

        fun from(positionMillis: Int, durationMillis: Int): PlaybackProgress {
            val duration = durationMillis.coerceAtLeast(0)
            return PlaybackProgress(positionMillis.coerceIn(0, duration), duration)
        }

        fun seekTarget(positionMillis: Float, durationMillis: Int): Int? {
            if (durationMillis <= 0 || !positionMillis.isFinite()) return null
            return positionMillis.coerceIn(0f, durationMillis.toFloat()).toInt()
                .coerceIn(0, durationMillis)
        }
    }
}

/** Prevents a drag started on one queue entry from seeking a different entry on release. */
class PlaybackSeekSession<T : Any> {
    private var track: T? = null

    val isSeeking: Boolean get() = track != null

    fun begin(track: T, durationMillis: Int): Boolean {
        this.track = track.takeIf { durationMillis > 0 }
        return isSeeking
    }

    fun isValidFor(track: T, durationMillis: Int): Boolean =
        this.track == track && isSeeking && durationMillis > 0

    fun finish(positionMillis: Float, track: T, durationMillis: Int): Int? {
        val target = if (isValidFor(track, durationMillis)) {
            PlaybackProgress.seekTarget(positionMillis, durationMillis)
        } else null
        cancel()
        return target
    }

    fun cancel() {
        track = null
    }
}
