package code.name.monkey.retromusic.streaming

import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** Only one NewPipe player-cache operation may run. Foreground waiters go next. */
internal class StreamingExtractionGate {
    private val lock = ReentrantLock(true)
    private val available = lock.newCondition()
    private var occupied = false
    private var activeWaiters = 0

    fun <T> run(timeoutMs: Long, foreground: Boolean, operation: () -> T): T {
        val started = System.nanoTime()
        val deadline = started + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        if (!lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)) throw SocketTimeoutException()
        try {
            if (foreground) activeWaiters++
            try {
                while (occupied || (!foreground && activeWaiters > 0)) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) throw SocketTimeoutException("Extractor queue timed out")
                    available.awaitNanos(remaining)
                }
                occupied = true
            } finally {
                if (foreground) activeWaiters--
                available.signalAll()
            }
        } finally { lock.unlock() }

        try {
            val acquired = System.nanoTime()
            val remaining = deadline - acquired
            if (remaining <= 0) throw SocketTimeoutException("Extractor queue timed out")
            StreamingTiming.acquired(started, acquired)
            return NewPipeDownloader.withDeadline(TimeUnit.NANOSECONDS.toMillis(remaining), operation)
        } finally {
            lock.lock()
            try {
                occupied = false
                available.signalAll()
            } finally { lock.unlock() }
        }
    }
}
