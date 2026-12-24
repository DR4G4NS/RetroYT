package code.name.monkey.retromusic.util.theme

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.widget.FrameLayout
import code.name.monkey.retromusic.util.PreferenceUtil

/** The sliding player owns gestures; the visible mini and full players own their material. */
class GlassFrameLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    // BottomSheetBehavior installs an opaque MaterialShapeDrawable on its first layout.
    @Deprecated("Deprecated in Java")
    override fun setBackgroundDrawable(background: Drawable?) {
        @Suppress("DEPRECATION")
        super.setBackgroundDrawable(if (!isInEditMode && PreferenceUtil.isLiquidGlass) null else background)
    }
}
