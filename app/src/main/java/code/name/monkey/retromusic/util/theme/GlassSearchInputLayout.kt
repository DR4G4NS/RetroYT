package code.name.monkey.retromusic.util.theme

import android.content.Context
import android.util.AttributeSet
import code.name.monkey.retromusic.util.PreferenceUtil
import com.google.android.material.textfield.TextInputLayout

/** A floating search lens with the native text field, clear action and accessibility intact. */
class GlassSearchInputLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : TextInputLayout(context, attrs) {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isInEditMode || !PreferenceUtil.isLiquidGlass) return
        boxBackgroundMode = BOX_BACKGROUND_NONE
        isHintEnabled = false
        editText?.background = null
        LiquidGlass.installPane(this, 24f)
    }
}
