package code.name.monkey.retromusic.views

import kotlin.math.abs

/** Tracks an intentional upward drag without stealing horizontal seek gestures or taps. */
internal class SwipeUnlockGesture(private val touchSlop: Float) {
    private var startX = 0f
    private var startY = 0f
    private var rejected = false
    var isDragging = false
        private set
    var distance = 0f
        private set

    fun begin(x: Float, y: Float, protectedControl: Boolean = false) {
        startX = x
        startY = y
        rejected = protectedControl
        isDragging = false
        distance = 0f
    }

    fun move(x: Float, y: Float): Boolean {
        if (rejected) return false
        val dx = abs(x - startX)
        val upward = startY - y
        if (!isDragging) {
            if (upward < -touchSlop || (dx > touchSlop && dx >= upward * 0.8f)) {
                cancel()
                return false
            }
            if (upward <= touchSlop || upward < dx * 1.5f) return false
            isDragging = true
        }
        distance = upward.coerceAtLeast(0f)
        return true
    }

    fun shouldUnlock(requiredDistance: Float): Boolean =
        isDragging && !rejected && distance >= requiredDistance

    fun cancel() {
        rejected = true
        isDragging = false
        distance = 0f
    }
}
