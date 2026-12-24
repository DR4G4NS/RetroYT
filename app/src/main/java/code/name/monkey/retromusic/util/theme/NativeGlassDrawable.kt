package code.name.monkey.retromusic.util.theme

import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.PowerManager
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import code.name.monkey.retromusic.R
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * A native backdrop material. Only the layers behind [pane] enter the effect; the pane's
 * children (including text, artwork and video controls) are always drawn normally afterwards.
 * No screenshots, bitmap readbacks, WebViews, or continuously running animation are used.
 */
internal class NativeGlassDrawable(
    private val pane: View,
    private val cornerRadius: () -> Float,
) : Drawable(), View.OnAttachStateChangeListener {
    private val density = pane.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Path()
    private val rect = RectF()
    private val screenPosition = IntArray(2)
    private val fallbackColor = ContextCompat.getColor(pane.context, R.color.glass_pane)
    private val tintColor = ContextCompat.getColor(pane.context, R.color.glass_live_tint)
    private val highlightColor = ContextCompat.getColor(pane.context, R.color.glass_specular)
    private val edgeColor = ContextCompat.getColor(pane.context, R.color.glass_edge)
    private var scene: GlassScene? = null
    private var backdrop: Backdrop? = null
    private var opacity = 255
    private var gradientWidth = -1
    private var gradientWindowWidth = -1
    private var reflection: Shader? = null
    private val reflectionMatrix = Matrix()
    private var outlineRadius = -1f

    init {
        pane.addOnAttachStateChangeListener(this)
        if (pane.isAttachedToWindow) onViewAttachedToWindow(pane)
    }

    override fun onViewAttachedToWindow(view: View) {
        if (scene != null) return
        scene = GlassScene.obtain(view.rootView).also { it.add(this, pane) }
    }

    override fun onViewDetachedFromWindow(view: View) {
        scene?.remove(this)
        scene = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) backdrop?.release()
        backdrop = null
    }

    override fun onBoundsChange(bounds: Rect) {
        rect.set(bounds)
        gradientWidth = -1
        outlineRadius = -1f
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val radius = cornerRadius().coerceAtMost(min(rect.width(), rect.height()) / 2f)
        if (radius != outlineRadius) {
            outlineRadius = radius
            outline.rewind()
            outline.addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
        val save = if (opacity < 255) canvas.saveLayerAlpha(rect, opacity) else canvas.save()
        canvas.clipPath(outline)
        val live = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            canvas.isHardwareAccelerated && !GlassScene.recordingBackdrop &&
            scene?.allowBlur == true && pane.isAttachedToWindow
        val sampled = if (live) {
            if (backdrop == null) backdrop = Backdrop(pane, density)
            backdrop?.draw(canvas, bounds, checkNotNull(scene)) == true
        } else false
        paint.shader = null
        paint.color = if (sampled) tintColor else fallbackColor
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(rect, radius, radius, paint)

        // The light stays in window coordinates as a card moves beneath it. Motion comes
        // from the actual scroll/drag, so reduced-motion users get no extra animation.
        pane.getLocationInWindow(screenPosition)
        val position = screenPosition[0] + screenPosition[1] / 2
        val windowWidth = pane.rootView.width.coerceAtLeast(bounds.width())
        if (gradientWidth != bounds.width() || gradientWindowWidth != windowWidth) {
            gradientWidth = bounds.width()
            gradientWindowWidth = windowWidth
            val travel = windowWidth.toFloat()
            val light = travel * 0.3f
            reflection = LinearGradient(light - travel, 0f, light + travel, rect.height(),
                intArrayOf(0, highlightColor, 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        // Move the existing shader instead of allocating a shader and two arrays per scroll frame.
        reflectionMatrix.setTranslate(-position * 0.35f, 0f)
        reflection?.setLocalMatrix(reflectionMatrix)
        paint.shader = reflection
        paint.alpha = 255
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        paint.color = edgeColor
        paint.strokeWidth = density
        paint.style = Paint.Style.STROKE
        rect.inset(density / 2, density / 2)
        canvas.drawRoundRect(rect, radius, radius, paint)
        rect.set(bounds)
        paint.style = Paint.Style.FILL
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        opacity = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    @RequiresApi(Build.VERSION_CODES.S)
    private class Backdrop(private val pane: View, private val density: Float) {
        private val node = RenderNode("RetroYT glass backdrop")
        private val transform = Matrix()
        private val inverse = Matrix()
        private val sourceRect = RectF()
        private val ancestors = ArrayList<View>()
        private val childOrders = ArrayList<ArrayList<View>>()
        private var width = 0
        private var height = 0
        private var scale = 1f
        private val padding = 24f * density
        private var revision = -1L

        fun draw(canvas: Canvas, bounds: Rect, scene: GlassScene): Boolean {
            val root = pane.rootView
            if (root === pane || root.width == 0 || root.height == 0) return false
            // Quarter pixel count on phones, capped textures on tablets and expanded sheets.
            val nextScale = min(0.5f, 768f / (max(bounds.width(), bounds.height()) + padding * 2))
            val nextWidth = ceil((bounds.width() + padding * 2) * nextScale).toInt()
            val nextHeight = ceil((bounds.height() + padding * 2) * nextScale).toInt()
            if (width != nextWidth || height != nextHeight || scale != nextScale) {
                width = nextWidth
                height = nextHeight
                scale = nextScale
                node.setPosition(0, 0, width, height)
                node.setRenderEffect(scene.effect(width, height, scale, padding))
                revision = -1L
            }
            if (revision != scene.revision || !node.hasDisplayList()) {
                ancestors.clear()
                var ancestor: View? = pane
                while (ancestor != null) {
                    ancestors.add(ancestor)
                    ancestor = ancestor.parent as? View
                }
                ancestors.reverse()
                transform.reset()
                pane.transformMatrixToGlobal(transform)
                if (!transform.invert(inverse)) return false
                transform.reset()
                root.transformMatrixToGlobal(transform)
                inverse.preConcat(transform)
                val recording = node.beginRecording(width, height)
                GlassScene.recordingBackdrop = true
                try {
                    recording.scale(scale, scale)
                    recording.translate(padding, padding)
                    recording.concat(inverse)
                    drawBehind(recording, 0)
                    revision = scene.revision
                } finally {
                    node.endRecording()
                    GlassScene.recordingBackdrop = false
                }
            }
            val save = canvas.save()
            canvas.translate(bounds.left - padding, bounds.top - padding)
            canvas.scale(1f / scale, 1f / scale)
            canvas.drawRenderNode(node)
            canvas.restoreToCount(save)
            return true
        }

        private fun drawBehind(canvas: Canvas, index: Int) {
            val parent = ancestors[index] as? ViewGroup ?: return
            parent.background?.draw(canvas)
            val next = ancestors.getOrNull(index + 1) ?: return
            val save = canvas.save()
            clipChildren(canvas, parent)
            val ordered = orderedChildren(parent, index)
            for (child in ordered) {
                if (child === next) break
                drawChild(canvas, parent, child, index + 1)
            }
            if (next !== pane) {
                canvas.translate((next.left - parent.scrollX).toFloat(),
                    (next.top - parent.scrollY).toFloat())
                canvas.concat(next.matrix)
                drawBehind(canvas, index + 1)
            }
            canvas.restoreToCount(save)
        }

        private fun drawChild(canvas: Canvas, parent: ViewGroup, child: View, depth: Int) {
            if (child.visibility != View.VISIBLE || child.alpha <= 0f) return
            val save = canvas.save()
            canvas.translate((child.left - parent.scrollX).toFloat(),
                (child.top - parent.scrollY).toFloat())
            canvas.concat(child.matrix)
            sourceRect.set(0f, 0f, child.width.toFloat(), child.height.toFloat())
            // A nonclipping group can have children extending into the sampled area.
            val unclipped = child is ViewGroup && !child.clipChildren
            if (unclipped || !canvas.quickReject(sourceRect)) {
                val layer = if (child.alpha < 1f) canvas.saveLayerAlpha(null,
                    (child.alpha * 255).toInt()) else -1
                if (child is ViewGroup) {
                    // Never call ViewGroup.draw here: its cached child display lists can
                    // contain live glass nodes, creating feedback/cycles between panes.
                    child.background?.draw(canvas)
                    val clip = canvas.save()
                    clipChildren(canvas, child)
                    for (descendant in orderedChildren(child, depth)) {
                        drawChild(canvas, child, descendant, depth + 1)
                    }
                    canvas.restoreToCount(clip)
                    child.foreground?.draw(canvas)
                } else {
                    child.draw(canvas)
                }
                if (layer != -1) canvas.restoreToCount(layer)
            }
            canvas.restoreToCount(save)
        }

        private fun clipChildren(canvas: Canvas, parent: ViewGroup) {
            if (parent.clipToPadding) {
                canvas.clipRect(parent.paddingLeft, parent.paddingTop,
                    parent.width - parent.paddingRight, parent.height - parent.paddingBottom)
            } else if (parent.clipChildren) canvas.clipRect(0, 0, parent.width, parent.height)
        }

        private fun orderedChildren(parent: ViewGroup, depth: Int): List<View> {
            while (childOrders.size <= depth) childOrders.add(ArrayList())
            val ordered = childOrders[depth]
            ordered.clear()
            // Stable insertion preserves RecyclerView drawing order at equal Z and avoids
            // allocating maps, sorted lists, and temporary arrays on every scroll frame.
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(parent.getChildDrawingOrder(index))
                var position = ordered.size
                ordered.add(child)
                while (position > 0 && ordered[position - 1].z > child.z) {
                    ordered[position] = ordered[position - 1]
                    position--
                }
                ordered[position] = child
            }
            return ordered
        }

        fun release() = node.discardDisplayList()
    }
}

/** One observer per window, owned only while glass panes are attached to it. */
private class GlassScene(private val root: View) : ViewTreeObserver.OnPreDrawListener,
    ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnGlobalLayoutListener {
    private val panes = LinkedHashMap<NativeGlassDrawable, View>()
    private val power = root.context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val lowRam = (root.context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
        ?.isLowRamDevice == true
    private val visible = Rect()
    private val observer = root.viewTreeObserver
    private var previousContentStamp = 0L
    private var contentStamp = 0L
    private var contentDirty = false
    private var geometryChanged = true
    private data class EffectSize(val width: Int, val height: Int, val scale: Float)
    private val effects = LruCache<EffectSize, RenderEffect>(12)
    var revision = 0L
        private set
    var allowBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        !lowRam && power?.isPowerSaveMode != true
        private set

    init {
        observer.addOnPreDrawListener(this)
        observer.addOnScrollChangedListener(this)
        observer.addOnGlobalLayoutListener(this)
    }

    fun add(drawable: NativeGlassDrawable, pane: View) {
        panes[drawable] = pane
        geometryChanged = true
    }

    fun remove(drawable: NativeGlassDrawable) {
        panes.remove(drawable)
        if (panes.isNotEmpty()) return
        if (observer.isAlive) {
            observer.removeOnPreDrawListener(this)
            observer.removeOnScrollChangedListener(this)
            observer.removeOnGlobalLayoutListener(this)
        }
        root.setTag(R.id.liquid_glass_scene, null)
    }

    override fun onPreDraw(): Boolean {
        val enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !lowRam && power?.isPowerSaveMode != true
        val powerChanged = enabled != allowBlur
        allowBlur = enabled
        if (!enabled && !powerChanged) return true
        // A stationary toolbar must also update when artwork/content behind it changes.
        // Inspect the existing frame rather than running a timer or self-sustaining animator.
        contentStamp = 1L
        contentDirty = false
        inspectContent(root)
        if (powerChanged || geometryChanged || contentDirty || contentStamp != previousContentStamp) {
            previousContentStamp = contentStamp
            geometryChanged = false
            revision++
            invalidateVisible()
        }
        return true
    }

    override fun onScrollChanged() { geometryChanged = true }
    override fun onGlobalLayout() { geometryChanged = true }

    /** Returns whether the branch contains glass, so our invalidations cannot feed themselves. */
    private fun inspectContent(view: View): Boolean {
        if (view.visibility != View.VISIBLE || view.alpha <= 0f) return false
        var containsGlass = view.background is NativeGlassDrawable
        mix(System.identityHashCode(view))
        mix(System.identityHashCode(view.background))
        mix(view.left)
        mix(view.top)
        mix(view.width)
        mix(view.height)
        mix(view.scrollX)
        mix(view.scrollY)
        mix(view.translationX.toBits())
        mix(view.translationY.toBits())
        mix(view.scaleX.toBits())
        mix(view.scaleY.toBits())
        mix(view.rotation.toBits())
        mix(view.z.toBits())
        mix(view.alpha.toBits())
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                if (inspectContent(view.getChildAt(index))) containsGlass = true
            }
        }
        // Invisible clipped children may stay dirty forever; do not let them sustain frames.
        // Ancestors of panes also become dirty when we invalidate the material itself.
        if (!containsGlass && view.isDirty && view.getGlobalVisibleRect(visible)) contentDirty = true
        return containsGlass
    }

    private fun mix(value: Int) { contentStamp = contentStamp * 31L + value }

    private fun invalidateVisible() {
        for ((drawable, view) in panes) {
            if (view.isShown && view.getGlobalVisibleRect(visible)) drawable.invalidateSelf()
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun effect(width: Int, height: Int, scale: Float, padding: Float): RenderEffect {
        val key = EffectSize(width, height, scale)
        effects.get(key)?.let { return it }
        val density = root.resources.displayMetrics.density
        val blur = RenderEffect.createBlurEffect(18f * density * scale,
            18f * density * scale, Shader.TileMode.CLAMP)
        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val shader = RuntimeShader("""
                uniform shader backdrop;
                uniform float2 size;
                uniform float inset;
                uniform float strength;
                half4 main(float2 p) {
                    float2 position = (p - inset) / size * 2.0 - 1.0;
                    float edge = smoothstep(0.72, 1.0, max(abs(position.x), abs(position.y)));
                    return backdrop.eval(p - position * edge * strength * 2.0);
                }
            """.trimIndent())
            shader.setFloatUniform("size", max(1f, width - padding * scale * 2f),
                max(1f, height - padding * scale * 2f))
            shader.setFloatUniform("inset", padding * scale)
            shader.setFloatUniform("strength", density * scale)
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "backdrop"), blur)
        } else blur
        effects.put(key, effect)
        return effect
    }

    companion object {
        // Drawing is confined to the UI thread. Nested panes use their fallback while sampled,
        // preventing recursion and feedback from previously blurred pixels.
        var recordingBackdrop = false

        fun obtain(root: View): GlassScene =
            root.getTag(R.id.liquid_glass_scene) as? GlassScene ?: GlassScene(root).also {
                root.setTag(R.id.liquid_glass_scene, it)
            }
    }
}
