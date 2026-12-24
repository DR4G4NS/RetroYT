package code.name.monkey.retromusic.util.theme

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import android.view.MotionEvent
import code.name.monkey.retromusic.util.PreferenceUtil
import com.google.android.material.card.MaterialCardView

/** Material retains its ripple, check state and semantics around a separate optical layer. */
class GlassMaterialCardView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialCardViewStyle
) : MaterialCardView(context, attrs, defStyleAttr) {
    private var material: LiquidGlassDrawable? = null
    private var motion: GlassMotion? = null
    private val superDispatch = GlassMotion.Dispatch { super.dispatchTouchEvent(it) }

    internal val hasGlass get() = material != null

    internal fun installGlass() {
        if (!PreferenceUtil.isLiquidGlass || material != null || isInEditMode) return
        if (radius < 1f) radius = LiquidGlassDrawable.MIN_RADIUS_DP * resources.displayMetrics.density
        material = LiquidGlass.cardMaterial(this, radius).also { it.callback = this }
        setCardBackgroundColor(Color.TRANSPARENT)
        strokeWidth = 0
        cardElevation = 0f
        setWillNotDraw(false)
        // Interactive cards get the component's tap/drag motion; full-screen hosts such as the
        // player card stay still so a tap anywhere never pulses the whole screen.
        motion = GlassMotion.attach(this, claimsDrag = false) { card ->
            val root = card.rootView
            card.isClickable && card.width * card.height * 2 < root.width * root.height
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        installGlass()
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        motion?.dispatchTouchEvent(event, superDispatch) ?: super.dispatchTouchEvent(event)
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        motion?.onHoverEvent(event)
        return super.dispatchHoverEvent(event)
    }
    override fun onDraw(canvas: Canvas) {
        drawGlass(canvas)
        super.onDraw(canvas)
    }
    internal fun drawGlass(canvas: Canvas) {
        material?.apply {
            radiusPx = radius
            setBounds(0, 0, width, height)
            draw(canvas)
        }
    }
    override fun verifyDrawable(who: android.graphics.drawable.Drawable) =
        who === material || super.verifyDrawable(who)
    override fun onDetachedFromWindow() {
        // Recycled rows keep their material; only transient motion is cleared.
        motion?.reset()
        super.onDetachedFromWindow()
    }
}
