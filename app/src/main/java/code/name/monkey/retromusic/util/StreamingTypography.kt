package code.name.monkey.retromusic.util

import android.animation.ValueAnimator
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import java.util.WeakHashMap
import kotlin.math.abs

/** Readable native metadata sizing, edge fades and transitions for RetroYT surfaces. */
object StreamingTypography {
    private data class LineSize(val minSp: Int, val maxSp: Int)
    private val lineSizes = WeakHashMap<TextView, LineSize>()

    fun configure(title: TextView, artist: TextView) {
        configureLine(title, 18, 22)
        configureLine(artist, 13, 16)
    }

    fun configureCard(title: TextView, subtitle: TextView) {
        title.maxLines = 2
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(title, 14, 16, 1,
            android.util.TypedValue.COMPLEX_UNIT_SP)
        title.isHorizontalFadingEdgeEnabled = true
        subtitle.isHorizontalFadingEdgeEnabled = true
    }

    fun configureCompact(title: TextView, artist: TextView) {
        configureLine(title, 13, 16)
        configureLine(artist, 11, 13)
    }

    private fun configureLine(view: TextView, minSp: Int, maxSp: Int) {
        // Framework autosizing repeatedly measures an unbounded single-line marquee. A status
        // row appearing/disappearing can then restart it and oscillate its font size. Size only
        // on a real width/text change; StreamingMarqueeTextView owns continuous scrolling.
        TextViewCompat.setAutoSizeTextTypeWithDefaults(view, TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
        view.setSingleLine(true)
        // StreamingMarqueeTextView owns continuous motion; the platform marquee pauses
        // and restarts each cycle. Keep a native static fallback for reduced motion.
        view.ellipsize = TextUtils.TruncateAt.END
        view.isSelected = false
        view.isHorizontalFadingEdgeEnabled = true
        view.setFadingEdgeLength((24 * view.resources.displayMetrics.density).toInt())
        if (lineSizes.put(view, LineSize(minSp, maxSp)) == null) {
            view.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) sizeLine(view)
            }
        }
        sizeLine(view)
    }

    private fun sizeLine(view: TextView) {
        val size = lineSizes[view] ?: return
        val width = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
        if (width <= 0) return
        val density = view.resources.displayMetrics.scaledDensity
        val measure = android.text.TextPaint(view.paint)
        var chosen = size.maxSp
        while (chosen > size.minSp) {
            measure.textSize = chosen * density
            if (measure.measureText(view.text.toString()) <= width) break
            chosen--
        }
        if (abs(view.textSize - chosen * density) > 0.5f) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, chosen.toFloat())
        }
    }

    fun setText(view: TextView, text: CharSequence, animate: Boolean = true) {
        if (view.text.toString() == text.toString()) return
        view.animate().cancel()
        // Text updates immediately, so rapid skips never leave the previous song visible.
        view.text = text
        sizeLine(view)
        val animationsEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            ValueAnimator.areAnimatorsEnabled() else Settings.Global.getFloat(view.context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
        if (animate && animationsEnabled && view.isAttachedToWindow) {
            view.alpha = 0.35f
            view.animate().alpha(1f).setDuration(180L).start()
        } else view.alpha = 1f
    }
}
