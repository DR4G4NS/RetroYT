package code.name.monkey.retromusic.service

import java.util.concurrent.atomic.AtomicLong

/** Orders user playback intentions independently from delayed preparation callbacks. */
internal class PlaybackRequestGate {
    private val generation = AtomicLong()

    fun begin(): Long = generation.incrementAndGet()

    fun current(): Long = generation.get()

    fun isCurrent(request: Long): Boolean = generation.get() == request
}
