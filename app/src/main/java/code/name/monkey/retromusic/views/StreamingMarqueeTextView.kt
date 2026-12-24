package code.name.monkey.retromusic.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import code.name.monkey.retromusic.util.advanceMarqueeOffset
import com.google.android.material.textview.MaterialTextView
import kotlin.math.ceil
import kotlin.math.max

/** A native text strip whose second copy enters before the first leaves the viewport. */
class StreamingMarqueeTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : MaterialTextView(context, attrs, defStyleAttr) {
    private var strip: StaticLayout? = null
    private var source = ""
    private var sourceSize = Float.NaN
    private var sourceScale = Float.NaN
    private var sourceSpacing = Float.NaN
    private var sourceTypeface: Typeface? = null
    private var offsetPx = 0.0
    private var cyclePx = 0.0
    private var lastFrameNanos = 0L
    private var moving = false
    private var scheduler: Choreographer? = null
    private var framePosted = false
    private val visibleBounds = Rect()
    private var scrollObserver: ViewTreeObserver? = null
    private val scrollListener = ViewTreeObserver.OnScrollChangedListener {
        val viewport = width - compoundPaddingLeft - compoundPaddingRight
        if (!moving && viewport > 0 && (strip?.getLineWidth(0) ?: 0f) > viewport && motionAllowed()) {
            // A parent may reveal an unchanged display list without calling onDraw.
            // Wake the strip explicitly when it returns to the scroll viewport.
            invalidate()
        }
    }
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val frame = Choreographer.FrameCallback { time ->
        framePosted = false
        if (moving && motionAllowed()) {
            if (lastFrameNanos != 0L) {
                offsetPx = advanceMarqueeOffset(offsetPx, time - lastFrameNanos,
                    30.0 * resources.displayMetrics.density, cyclePx)
            }
            lastFrameNanos = time
            invalidate()
            scheduleFrame()
        } else {
            stopMotion()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val displayText = transformationMethod?.getTransformation(text, this) ?: text
        val value = displayText.toString()
        if (strip == null || source != value || sourceSize != textSize ||
            sourceScale != textScaleX || sourceSpacing != letterSpacing || sourceTypeface != typeface) {
            // Layout passes and playback progress do not restart the motion. New metadata does.
            if (source != value) offsetPx = 0.0
            source = value
            sourceSize = textSize
            sourceScale = textScaleX
            sourceSpacing = letterSpacing
            sourceTypeface = typeface
            val width = ceil(Layout.getDesiredWidth(displayText, paint).toDouble()).toInt().coerceAtLeast(1)
            strip = StaticLayout.Builder.obtain(displayText, 0, displayText.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setIncludePad(includeFontPadding)
                .setMaxLines(1)
                .build()
        }
        val textLayout = strip ?: return super.onDraw(canvas)
        val viewport = width - compoundPaddingLeft - compoundPaddingRight
        val textWidth = textLayout.getLineWidth(0)
        // Native static ellipsizing preserves bidi shaping, full accessibility text and
        // reduced-motion preferences without reversing a mixed-direction string.
        if (viewport <= 0 || textWidth <= viewport || layoutDirection == View.LAYOUT_DIRECTION_RTL ||
            textLayout.getParagraphDirection(0) != Layout.DIR_LEFT_TO_RIGHT || !motionAllowed()) {
            stopMotion()
            super.onDraw(canvas)
            return
        }
        cyclePx = textWidth + max(40f * resources.displayMetrics.density, viewport * 0.2f).toDouble()
        offsetPx = advanceMarqueeOffset(offsetPx, 0L, 0.0, cyclePx)
        moving = true
        paint.color = currentTextColor
        paint.drawableState = drawableState
        val saved = canvas.save()
        // TextView can scroll its wide single-line layout to honour centered/right
        // gravity. View draws in those scrolled coordinates; our strip and clip are
        // viewport-relative, so undo that native offset before drawing either copy.
        canvas.translate(scrollX.toFloat(), scrollY.toFloat())
        canvas.clipRect(compoundPaddingLeft, 0, width - compoundPaddingRight, height)
        canvas.translate(compoundPaddingLeft - offsetPx.toFloat() - textLayout.getLineLeft(0),
            (baseline - textLayout.getLineBaseline(0)).toFloat())
        textLayout.draw(canvas)
        canvas.translate(cyclePx.toFloat(), 0f)
        textLayout.draw(canvas)
        canvas.restoreToCount(saved)
        scheduleFrame()
    }

    private fun motionAllowed(): Boolean = isAttachedToWindow && isShown &&
        windowVisibility == View.VISIBLE && hasWindowFocus() && getLocalVisibleRect(visibleBounds) &&
        accessibility?.isTouchExplorationEnabled != true &&
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled()
        else Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

    private fun scheduleFrame() {
        if (framePosted) return
        val clock = scheduler ?: Choreographer.getInstance().also { scheduler = it }
        framePosted = true
        clock.postFrameCallback(frame)
    }

    private fun stopMotion() {
        moving = false
        lastFrameNanos = 0L
        // scheduler is null during constructor callbacks and until the first animated draw.
        scheduler?.removeFrameCallback(frame)
        framePosted = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scrollObserver = viewTreeObserver.also { it.addOnScrollChangedListener(scrollListener) }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) stopMotion() else invalidate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) stopMotion() else invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) stopMotion() else invalidate()
    }

    override fun onDetachedFromWindow() {
        scrollObserver?.takeIf { it.isAlive }?.removeOnScrollChangedListener(scrollListener)
        scrollObserver = null
        stopMotion()
        super.onDetachedFromWindow()
    }

    // The fade belongs to the viewport, not the repeating phase: otherwise it flashes
    // off at each wrap, even though the two copies join at the same screen position.
    override fun getLeftFadingEdgeStrength(): Float = if (moving) 1f else 0f

    override fun getRightFadingEdgeStrength(): Float = if (moving) 1f else 0f
}
