package code.name.monkey.retromusic.util.theme

import android.animation.ValueAnimator
import android.graphics.Matrix
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.animation.AnimationUtils
import android.widget.AbsListView
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.ViewPager
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.util.PreferenceUtil
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import java.util.WeakHashMap

/**
 * Small elastic feedback on a render-thread animation matrix, independent of layout and player
 * gestures. Travel saturates as the finger moves farther away; temporary layout clipping is
 * relaxed until the spring settles, while scrolling viewport and rounded masks remain intact.
 */
internal class GlassMotion private constructor(
    private val view: View,
    private val claimsDrag: Boolean,
    private val engages: (View) -> Boolean,
) : Runnable {
    fun interface Dispatch { fun dispatch(event: MotionEvent): Boolean }

    private val density = view.resources.displayMetrics.density
    private val dragThreshold = DRAG_THRESHOLD_DP * density
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private val scale = Spring(1f, restDelta = .005f, restSpeed = 10f)
    private val offsetX = Spring(0f, restDelta = density, restSpeed = 10f * density)
    private val offsetY = Spring(0f, restDelta = density, restSpeed = 10f * density)
    private val matrix = Matrix()
    private var applied = false
    private var scheduled = false
    private var engaged = false
    private var pressed = false
    private var hovered = false
    private var dragging = false
    private var claimed = false
    private var downX = 0f
    private var downY = 0f
    private val unclippedParents = ArrayList<ViewGroup>()

    fun dispatchTouchEvent(event: MotionEvent, dispatch: Dispatch): Boolean {
        if (!motionEnabled()) return dispatch.dispatch(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            engaged = PreferenceUtil.isLiquidGlass && view.isEnabled && engages(view)
            if (!engaged) return dispatch.dispatch(event)
            allowOverhang()
            downX = event.rawX
            downY = event.rawY
            pressed = true
            dragging = false
            claimed = false
            settle()
            // A draggable pane owns its gesture stream even where no child consumed the press.
            return dispatch.dispatch(event) || claimsDrag
        }
        if (!engaged) return dispatch.dispatch(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                val distance = hypot(dx, dy)
                if (!dragging && distance >= dragThreshold) {
                    dragging = true
                    settle()
                }
                if (dragging) {
                    offsetX.snap(elasticOffset(dx))
                    offsetY.snap(elasticOffset(dy))
                    apply()
                }
                if (claimsDrag && !claimed && distance >= touchSlop) {
                    claimed = true
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    dispatch.dispatch(cancel)
                    cancel.recycle()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val handled = claimed || dispatch.dispatch(event)
                release()
                return handled
            }
        }
        return claimed || dispatch.dispatch(event)
    }

    fun onHoverEvent(event: MotionEvent) {
        if (!motionEnabled() || !PreferenceUtil.isLiquidGlass) return
        val inside = event.x >= 0f && event.y >= 0f && event.x <= view.width && event.y <= view.height
        val next = when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> inside
            // A ViewGroup receives EXIT whenever the pointer enters one of its children.
            MotionEvent.ACTION_HOVER_EXIT -> inside && hovered
            else -> return
        }
        if (next != hovered) {
            hovered = next
            if (next) allowOverhang()
            settle()
        }
    }

    /** Inverse of the visual offset so refraction stays anchored to the screen, like a real lens. */
    fun invertInto(out: Matrix): Boolean = applied && matrix.invert(out)

    fun reset() {
        view.removeCallbacks(this)
        scheduled = false
        engaged = false
        pressed = false
        hovered = false
        dragging = false
        claimed = false
        scale.snap(1f)
        offsetX.snap(0f)
        offsetY.snap(0f)
        apply()
        restoreClipping()
    }

    private fun release() {
        pressed = false
        dragging = false
        claimed = false
        engaged = false
        val now = AnimationUtils.currentAnimationTimeMillis()
        // Motion's inertia starts out of bounds, so it hands over to the bounce spring at zero velocity.
        offsetX.animateTo(0f, BOUNCE_STIFFNESS, BOUNCE_DAMPING, now, initialVelocity = 0f)
        offsetY.animateTo(0f, BOUNCE_STIFFNESS, BOUNCE_DAMPING, now, initialVelocity = 0f)
        settle()
    }

    private fun elasticOffset(distance: Float): Float {
        val movement = distance * DRAG_ELASTIC
        return movement / (1f + abs(movement) / (MAX_DRAG_DP * density))
    }

    private fun allowOverhang() {
        if (unclippedParents.isNotEmpty()) return
        var parent = view.parent as? ViewGroup
        while (parent != null && parent !== view.rootView && !parent.clipToOutline &&
            parent !is RecyclerView && parent !is ScrollView && parent !is NestedScrollView &&
            parent !is HorizontalScrollView && parent !is AbsListView && parent !is ViewPager) {
            val state = clipping.getOrPut(parent) { Clipping(parent.clipChildren, parent.clipToPadding) }
            state.users++
            parent.clipChildren = false
            parent.clipToPadding = false
            unclippedParents.add(parent)
            parent = parent.parent as? ViewGroup
        }
    }

    private fun restoreClipping() {
        unclippedParents.forEach { parent ->
            val state = clipping[parent] ?: return@forEach
            state.users--
            if (state.users == 0) {
                parent.clipChildren = state.children
                parent.clipToPadding = state.padding
                clipping.remove(parent)
            }
        }
        unclippedParents.clear()
    }

    private fun settle() {
        val target = when {
            dragging -> WHILE_DRAG
            pressed -> WHILE_TAP
            hovered -> WHILE_HOVER
            else -> 1f
        }
        scale.animateTo(target, SCALE_STIFFNESS, SCALE_DAMPING, AnimationUtils.currentAnimationTimeMillis())
        schedule()
    }

    private fun schedule() {
        if (scheduled) return
        scheduled = true
        view.postOnAnimation(this)
    }

    private fun motionEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ValueAnimator.areAnimatorsEnabled()) return true
        if (engaged || hovered || scheduled || applied || unclippedParents.isNotEmpty()) reset()
        return false
    }

    override fun run() {
        if (!motionEnabled()) return
        scheduled = false
        val now = AnimationUtils.currentAnimationTimeMillis()
        val moving = scale.step(now) or offsetX.step(now) or offsetY.step(now)
        apply()
        if (moving) schedule()
        else if (!pressed && !hovered) restoreClipping()
    }

    private fun apply() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val s = scale.value
        val x = offsetX.value
        val y = offsetY.value
        val identity = s == 1f && x == 0f && y == 0f
        if (identity && !applied) return
        if (identity) {
            view.animationMatrix = null
        } else {
            matrix.setScale(s, s, view.width * .5f, view.height * .5f)
            matrix.postTranslate(x, y)
            view.animationMatrix = matrix
        }
        applied = !identity
        // Animation matrices do not re-record the display list; the glass layer must resample.
        view.invalidate()
    }

    /** Closed-form damped spring with mass 1, matching Motion's spring generator. */
    private class Spring(var value: Float, private val restDelta: Float, private val restSpeed: Float) {
        private var target = value
        private var origin = value
        private var initialVelocity = 0f
        private var stiffness = 0f
        private var damping = 0f
        private var start = 0L
        private var velocity = 0f
        private var running = false

        fun snap(to: Float) {
            value = to
            target = to
            velocity = 0f
            running = false
        }

        fun animateTo(to: Float, stiffness: Float, damping: Float, now: Long, initialVelocity: Float = velocity) {
            if (to == target && (running || value == to)) return
            origin = value
            target = to
            this.initialVelocity = initialVelocity
            this.stiffness = stiffness
            this.damping = damping
            start = now
            running = true
        }

        fun step(now: Long): Boolean {
            if (!running) return false
            val t = (now - start) / 1000f
            val delta = displacement(t)
            value = target + delta
            velocity = if (t > SAMPLE) (delta - displacement(t - SAMPLE)) / SAMPLE else initialVelocity
            if (abs(delta) <= restDelta && abs(velocity) <= restSpeed) {
                snap(target)
                return false
            }
            return true
        }

        private fun displacement(t: Float): Float {
            val x0 = origin - target
            val v0 = initialVelocity
            val w0 = sqrt(stiffness)
            val zeta = damping / (2f * w0)
            val envelope = exp(-zeta * w0 * t)
            return when {
                zeta < 1f -> {
                    val wd = w0 * sqrt(1f - zeta * zeta)
                    envelope * (x0 * cos(wd * t) + (v0 + zeta * w0 * x0) / wd * sin(wd * t))
                }
                zeta == 1f -> envelope * (x0 + (v0 + w0 * x0) * t)
                else -> {
                    val wd = w0 * sqrt(zeta * zeta - 1f)
                    envelope * (x0 * cosh(wd * t) + (v0 + zeta * w0 * x0) / wd * sinh(wd * t))
                }
            }
        }
    }

    companion object {
        private class Clipping(val children: Boolean, val padding: Boolean, var users: Int = 0)
        private val clipping = WeakHashMap<ViewGroup, Clipping>()
        private const val WHILE_HOVER = 1.01f
        private const val WHILE_TAP = .98f
        private const val WHILE_DRAG = 1.02f
        private const val DRAG_ELASTIC = .22f
        private const val MAX_DRAG_DP = 18f
        private const val DRAG_THRESHOLD_DP = 3f
        private const val BOUNCE_STIFFNESS = 300f
        private const val BOUNCE_DAMPING = 10f
        private const val SCALE_STIFFNESS = 550f
        private const val SCALE_DAMPING = 30f
        private const val SAMPLE = .005f

        fun of(view: View): GlassMotion? = view.getTag(R.id.liquid_glass_motion) as? GlassMotion

        /** Only Liquid Glass panes on API 29+ move; everything else keeps its stock behaviour. */
        fun attach(view: View, claimsDrag: Boolean, engages: (View) -> Boolean = { true }): GlassMotion? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !PreferenceUtil.isLiquidGlass || view.isInEditMode) return null
            of(view)?.let { return it }
            return GlassMotion(view, claimsDrag, engages).also { view.setTag(R.id.liquid_glass_motion, it) }
        }
    }
}
