package code.name.monkey.retromusic.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Hue around the rim, saturation toward the center; hex input provides an accessible alternative. */
class GlassColorWheelView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    private val huePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val saturationPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val hsv = floatArrayOf(0f, 0f, 1f)
    private var radius = 0f
    private var centerX = 0f
    private var centerY = 0f
    var onColorChanged: ((Int) -> Unit)? = null

    init { isClickable = true; isFocusable = true }

    fun setColor(color: Int) {
        Color.colorToHSV(color, hsv)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        centerX = w / 2f
        centerY = h / 2f
        radius = (min(w, h) / 2f - 12f * resources.displayMetrics.density).coerceAtLeast(1f)
        huePaint.shader = SweepGradient(centerX, centerY, intArrayOf(
            Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED
        ), null)
        saturationPaint.shader = RadialGradient(centerX, centerY, radius,
            Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawCircle(centerX, centerY, radius, huePaint)
        canvas.drawCircle(centerX, centerY, radius, saturationPaint)
        val angle = Math.toRadians(hsv[0].toDouble())
        val x = centerX + cos(angle).toFloat() * radius * hsv[1]
        val y = centerY + sin(angle).toFloat() * radius * hsv[1]
        markerPaint.color = Color.BLACK
        markerPaint.strokeWidth = 4f * resources.displayMetrics.density
        canvas.drawCircle(x, y, 7f * resources.displayMetrics.density, markerPaint)
        markerPaint.color = Color.WHITE
        markerPaint.strokeWidth = 2f * resources.displayMetrics.density
        canvas.drawCircle(x, y, 7f * resources.displayMetrics.density, markerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (hypot(event.x - centerX, event.y - centerY) > radius + 12f * resources.displayMetrics.density) return false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP -> { performClick(); parent?.requestDisallowInterceptTouchEvent(false) }
            MotionEvent.ACTION_CANCEL -> { parent?.requestDisallowInterceptTouchEvent(false); return true }
            MotionEvent.ACTION_MOVE -> Unit
            else -> return super.onTouchEvent(event)
        }
        hsv[0] = ((Math.toDegrees(atan2((event.y - centerY).toDouble(), (event.x - centerX).toDouble())) + 360) % 360).toFloat()
        hsv[1] = (hypot(event.x - centerX, event.y - centerY) / radius).coerceIn(0f, 1f)
        hsv[2] = 1f
        publishColor()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> hsv[0] = (hsv[0] + 355f) % 360f
            KeyEvent.KEYCODE_DPAD_RIGHT -> hsv[0] = (hsv[0] + 5f) % 360f
            KeyEvent.KEYCODE_DPAD_UP -> hsv[1] = (hsv[1] + .05f).coerceAtMost(1f)
            KeyEvent.KEYCODE_DPAD_DOWN -> hsv[1] = (hsv[1] - .05f).coerceAtLeast(0f)
            else -> return super.onKeyDown(keyCode, event)
        }
        publishColor()
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    private fun publishColor() { invalidate(); onColorChanged?.invoke(Color.HSVToColor(hsv)) }
}
