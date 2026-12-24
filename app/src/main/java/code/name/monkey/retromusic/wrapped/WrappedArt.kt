package code.name.monkey.retromusic.wrapped

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.withSave
import kotlin.math.max

/** Ink, light and a different record sleeve for each chapter. */
internal enum class Sleeve(val ink: Int, val light: Int, val accent: Int, val foil: Int) {
    PLUM(0xff210c3f.toInt(), 0xff7020c3.toInt(), 0xffedff65.toInt(), 0xffff58b1.toInt()),
    BLUE(0xff061748.toInt(), 0xff2444e6.toInt(), 0xff7bffdf.toInt(), 0xff75bbff.toInt()),
    CHERRY(0xff410d23.toInt(), 0xffbe1546.toInt(), 0xffffe28b.toInt(), 0xffff7959.toInt()),
    PINE(0xff02202a.toInt(), 0xff006655.toInt(), 0xffc4ff5c.toInt(), 0xff33e2ca.toInt()),
    INDIGO(0xff160c4e.toInt(), 0xff5b24dd.toInt(), 0xffffbded.toInt(), 0xff9986ff.toInt())
}

/** Rendered by the story clock. A banner or a paused story has no animation loop. */
class WrappedArt @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var backgroundInk: Shader? = null

    private fun updateInk() {
        if (width > 0 && height > 0) {
            backgroundInk = LinearGradient(0f, height.toFloat(), width.toFloat(), 0f, sleeve.ink, sleeve.light,
                Shader.TileMode.CLAMP)
        }
    }
    internal var buttonCenterX: Float? = null
        private set
    internal var buttonCenterY: Float? = null
        private set

    /** The button and this backdrop are siblings. Follow actual bounds, including RTL and large type. */
    internal fun centerOn(button: View) {
        button.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            buttonCenterX = (left + right) * .5f - this.left
            buttonCenterY = (top + bottom) * .5f - this.top
            invalidate()
        }
    }

    internal var sleeve = Sleeve.PLUM
        set(value) {
            field = value
            updateInk()
            invalidate()
        }
    var phase = 0f
        set(value) { field = value; invalidate() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateInk()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val banner = buttonCenterX != null
        paint.shader = backgroundInk ?: return
        // The grooves finish with low opacity. Every frame must first replace the entire sleeve.
        paint.alpha = 255
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        // Keep the rays in the 90 dp reserved by the label (42 dp centre + 48 dp radius).
        val radius = if (banner) minOf(h * .63f, 48f * resources.displayMetrics.density)
            else minOf(w * .54f, h * .34f)
        canvas.withSave {
            translate(buttonCenterX ?: w * 1.04f, buttonCenterY ?: h * .23f)
            rotate(phase * 65f)
            paint.color = sleeve.foil
            paint.alpha = if (banner) 174 else 74
            for (i in 0 until 20) {
                rotate(18f)
                val r = if (i % 2 == 0) radius else radius * (.76f + phase * .16f)
                drawRoundRect(-radius * .061f, -r, radius * .061f, -radius * .36f, radius, radius, paint)
            }
            paint.color = sleeve.accent
            paint.alpha = if (banner) 255 else 105
            drawCircle(0f, 0f, radius * .26f, paint)
            paint.color = sleeve.ink
            drawCircle(0f, 0f, radius * .07f, paint)
        }
        if (!banner) canvas.withSave {
            translate(-w * .08f, h * (1.01f - phase * .055f))
            rotate(phase * -32f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(2f, radius * .013f)
            paint.color = sleeve.accent
            for (i in 0..14) {
                paint.alpha = 96 - 6 * i
                val r = radius * (.47f + i * .06f)
                drawOval(-r, -r, r, r * 1.46f, paint)
                rotate(3f)
            }
        }
    }
}
