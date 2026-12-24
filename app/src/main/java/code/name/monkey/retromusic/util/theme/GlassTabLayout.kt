package code.name.monkey.retromusic.util.theme

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.util.PreferenceUtil
import com.google.android.material.tabs.TabLayout

/**
 * A segmented pill: the selected tab is the component's active row (solid, foreground text),
 * inset by the same 4dp gap on every side so it is concentric with the glass island.
 */
class GlassTabLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.tabStyle
) : TabLayout(context, attrs, defStyleAttr) {
    private var motion: GlassMotion? = null
    private var styled = false
    private val superDispatch = GlassMotion.Dispatch { super.dispatchTouchEvent(it) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isInEditMode || !PreferenceUtil.isLiquidGlass) return
        LiquidGlass.installTabs(this)
        if (!styled) {
            styled = true
            styleActivePill()
        }
        motion = GlassMotion.attach(this, claimsDrag = false)
    }

    private fun styleActivePill() {
        val density = resources.displayMetrics.density
        val pill = GradientDrawable().apply {
            cornerRadius = 100 * density
            setColor(ContextCompat.getColor(context, R.color.glass_active))
        }
        // The island uses layout margins, so the active segment has an even internal gap.
        val gap = (4 * density).toInt()
        setSelectedTabIndicator(InsetDrawable(pill, gap, gap, gap, gap))
        setSelectedTabIndicatorGravity(INDICATOR_GRAVITY_STRETCH)
        isTabIndicatorFullWidth = true
        super.setSelectedTabIndicatorColor(ContextCompat.getColor(context, R.color.glass_active))
        super.setTabTextColors(tabTextColors?.defaultColor ?: ContextCompat.getColor(context, R.color.glass_secondary_text),
            ContextCompat.getColor(context, R.color.glass_on_active))
        tabRippleColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.glass_hover))
    }

    // Palette-driven callers keep their unselected colour; the active pill keeps its contrast pair.
    override fun setSelectedTabIndicatorColor(color: Int) {
        super.setSelectedTabIndicatorColor(
            if (PreferenceUtil.isLiquidGlass) ContextCompat.getColor(context, R.color.glass_active) else color)
    }

    override fun setTabTextColors(textColor: ColorStateList?) {
        if (!PreferenceUtil.isLiquidGlass || textColor == null) return super.setTabTextColors(textColor)
        super.setTabTextColors(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(ContextCompat.getColor(context, R.color.glass_on_active), textColor.defaultColor)))
    }

    @Deprecated("Deprecated in Java")
    override fun setBackgroundDrawable(background: Drawable?) {
        if (LiquidGlass.keepsGlass(this, background)) return
        @Suppress("DEPRECATION")
        super.setBackgroundDrawable(background)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        motion?.dispatchTouchEvent(event, superDispatch) ?: super.dispatchTouchEvent(event)
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        motion?.onHoverEvent(event)
        return super.dispatchHoverEvent(event)
    }
    override fun onDetachedFromWindow() {
        motion?.reset()
        super.onDetachedFromWindow()
    }
}
