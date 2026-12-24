package code.name.monkey.retromusic.views

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/** The music controls remain ordinary children; only an upward drag outside them is intercepted. */
class SwipeUnlockLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    private val gesture = SwipeUnlockGesture(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    private val controlBounds = Rect()
    var protectedControls: View? = null
    var movingContent: View? = null
    var onUnlock: (() -> Unit)? = null
    var unlockEnabled = true
        set(value) {
            field = value
            if (!value) gesture.cancel()
        }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!unlockEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val controls = protectedControls
                val protectedControl = controls != null && controls.getGlobalVisibleRect(controlBounds) &&
                    controlBounds.contains(event.rawX.toInt(), event.rawY.toInt())
                gesture.begin(event.x, event.y, protectedControl)
                movingContent?.animate()?.cancel()
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount != 1) {
                    resetDrag()
                    return false
                }
                if (gesture.move(event.x, event.y)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    showDrag()
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> resetDrag()
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!unlockEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount != 1) resetDrag()
                else if (gesture.move(event.x, event.y)) showDrag()
            }
            MotionEvent.ACTION_UP -> {
                val dragged = gesture.isDragging
                gesture.move(event.x, event.y)
                val distance = (height * 0.12f).coerceIn(72f * density, 144f * density)
                val unlock = gesture.shouldUnlock(distance)
                resetDrag()
                if (unlock) onUnlock?.invoke()
                else if (!dragged) performClick()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> resetDrag()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    fun resetDrag() {
        gesture.cancel()
        parent?.requestDisallowInterceptTouchEvent(false)
        movingContent?.animate()?.translationY(0f)?.alpha(1f)
            ?.setInterpolator(DecelerateInterpolator())?.setDuration(160L)?.start()
    }

    private fun showDrag() {
        movingContent?.apply {
            translationY = -gesture.distance.coerceAtMost(180f * density)
            alpha = (1f - gesture.distance / height.coerceAtLeast(1)).coerceAtLeast(0.65f)
        }
    }

    override fun onDetachedFromWindow() {
        movingContent?.animate()?.cancel()
        onUnlock = null
        super.onDetachedFromWindow()
    }

    private val density get() = resources.displayMetrics.density
}
