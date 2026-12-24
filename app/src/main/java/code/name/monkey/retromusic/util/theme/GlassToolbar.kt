package code.name.monkey.retromusic.util.theme

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import com.google.android.material.appbar.MaterialToolbar

class GlassToolbar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.toolbarStyle
) : MaterialToolbar(context, attrs, defStyleAttr) {
    private var motion: GlassMotion? = null
    private val superDispatch = GlassMotion.Dispatch { super.dispatchTouchEvent(it) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isInEditMode) return
        LiquidGlass.installBar(this)
        motion = GlassMotion.attach(this, claimsDrag = true)
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        motion?.dispatchTouchEvent(event, superDispatch) ?: super.dispatchTouchEvent(event)
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        motion?.onHoverEvent(event)
        return super.dispatchHoverEvent(event)
    }
    // Screens recolour their toolbar with surface/palette colours; the glass pane stays.
    @Deprecated("Deprecated in Java")
    override fun setBackgroundDrawable(background: Drawable?) {
        if (LiquidGlass.keepsGlass(this, background)) return
        @Suppress("DEPRECATION")
        super.setBackgroundDrawable(background)
    }
    override fun onDetachedFromWindow() {
        motion?.reset()
        super.onDetachedFromWindow()
    }
}
