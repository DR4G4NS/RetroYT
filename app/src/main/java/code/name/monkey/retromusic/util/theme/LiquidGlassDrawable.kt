package code.name.monkey.retromusic.util.theme

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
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
import android.util.Log
import android.view.View
import android.widget.AbsListView
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.ViewPager
import code.name.monkey.retromusic.BuildConfig
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.util.PreferenceUtil
import java.lang.ref.WeakReference
import kotlin.math.ceil

/**
 * Native optical material behind real Material content. Floating controls share a live GPU
 * backdrop, with refraction and spectral separation following the entire curved perimeter.
 * Content cards use a separate shared ambience so their own artwork and text remain crisp.
 */
internal class LiquidGlassDrawable(
    view: View,
    radiusDp: Float,
    private val strong: Boolean = false,
    marginHorizontalDp: Float = 0f,
    marginVerticalDp: Float = 0f,
    private val softEdges: Boolean = false,
) : Drawable(), View.OnAttachStateChangeListener {
    private val target = WeakReference(view)
    private val density = view.resources.displayMetrics.density
    private val marginH = marginHorizontalDp * density
    private val marginV = marginVerticalDp * density
    private val floating = marginH > 0f || marginV > 0f
    private val optics = LiquidGlassOptics.fromTransparency(PreferenceUtil.liquidGlassTransparency)
    private val wash = LiquidGlass.materialColor(view.context, if (strong) R.color.glass_control else R.color.glass_pane)
    private val clearWash = LiquidGlass.materialColor(view.context, R.color.glass_pane)
    private val fallback = LiquidGlass.materialColor(view.context, R.color.glass_surface).let {
        // Older renderers retain a quiet legibility layer while still responding to clarity.
        val alpha = (Color.alpha(it) * optics.alphaMultiplier).toInt().coerceIn(176, 245)
        Color.argb(alpha, Color.red(it), Color.green(it), Color.blue(it))
    }
    private val rim = if (softEdges) Color.TRANSPARENT else ContextCompat.getColor(view.context, R.color.glass_rim)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pane = RectF()
    private val path = Path()
    private var backdrop: GlassBackdrop? = null
    private var placement = UNRESOLVED
    private var lens: Any? = null
    private var drawableAlpha = 255

    init {
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
    }

    /** Card shapes can change after inflation; the pane follows the live corner radius. */
    var radiusPx = (if (radiusDp > 0f) radiusDp else MIN_RADIUS_DP) * density

    private fun updatePane(view: View): Boolean {
        val b = bounds
        if (floating) {
            pane.set(b.left + marginH, b.top + view.paddingTop + marginV,
                b.right - marginH, b.bottom - view.paddingBottom - marginV)
        } else pane.set(b)
        return pane.width() > 1f && pane.height() > 1f
    }

    private fun cornerRadius() = minOf(if (radiusPx > 0f) radiusPx else MIN_RADIUS_DP * density,
        pane.width() * .5f, pane.height() * .5f)

    /**
     * Top-level scrolling cards sample only the ambient canvas. Nested controls stay clear:
     * a second lens on a parent lens would cover its face and make the content hierarchy noisy.
     */
    private fun resolvePlacement(view: View, scene: GlassBackdrop): Int {
        val root = scene.root ?: return CLEAR
        var parent = view.parent
        var scrolling = false
        while (parent is View) {
            if (parent === root) return if (scrolling) AMBIENT else LENS
            if (parent.background is LiquidGlassDrawable ||
                (parent is GlassMaterialCardView && parent.hasGlass)) return CLEAR
            if (parent is RecyclerView || parent is ScrollView || parent is NestedScrollView ||
                parent is HorizontalScrollView || parent is AbsListView || parent is ViewPager) scrolling = true
            parent = parent.parent
        }
        return CLEAR
    }

    override fun draw(canvas: Canvas) {
        val view = target.get() ?: return
        if (!view.isAttachedToWindow || !updatePane(view)) return
        // A dialog's outer surface uses the window compositor; sampling its own window would
        // exclude all its content and recurse when that surface is the local backdrop root.
        val windowSurface = LiquidGlass.isWindowSurface(view)
        val scene = if (windowSurface) null else connect(view)
        val radius = cornerRadius()
        path.reset()
        path.addRoundRect(pane, radius, radius, Path.Direction.CW)
        var face = if (windowSurface) wash else clearWash
        if (scene != null && placement == LENS && !scene.recording) {
            face = fallback
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated && scene.supported) {
                val source = scene.contentNode()
                val root = scene.root
                if (source != null && root != null && scene.isExcluded(view)) {
                    val live = lens as? Lens31 ?: Lens31(optics, softEdges).also { lens = it }
                    live.draw(canvas, view, root, source, pane, path, radius, density, strong, drawableAlpha)
                    face = wash
                }
            }
        } else if (scene != null && placement == AMBIENT && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            canvas.isHardwareAccelerated && scene.supported) {
            // Ambient sources contain no child views. Safe even while recording content for
            // the navigation lens, and no scrolling card has to become an excluded overlay.
            val source = scene.ambientNode()
            val root = scene.root
            if (source != null && root != null) {
                val live = lens as? Lens31 ?: Lens31(optics, softEdges).also { lens = it }
                live.draw(canvas, view, root, source, pane, path, radius, density, strong, drawableAlpha)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated && !faceUnavailable) {
            try {
                Face33.draw(canvas, bounds, pane, radius, density, face, rim, floating, drawableAlpha, optics)
                return
            } catch (error: IllegalArgumentException) {
                faceUnavailable = true
                if (BuildConfig.DEBUG) Log.w(TAG, "AGSL face unavailable; using compatibility material", error)
            }
        }
        drawCompat(canvas, radius, face)
    }

    fun releaseLens() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) (lens as? Lens31)?.release()
        lens = null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun refreshBackdrop(scene: GlassBackdrop) {
        val view = target.get() ?: return
        val root = scene.root ?: return
        val source = scene.contentNode() ?: return
        if (placement != LENS || !scene.isExcluded(view) || !updatePane(view)) return
        refreshLens(view, root, source)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun refreshAmbient(scene: GlassBackdrop) {
        val view = target.get() ?: return
        val root = scene.root ?: return
        if (placement != AMBIENT || !updatePane(view)) return
        val source = scene.ambientNode() ?: return
        refreshLens(view, root, source)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun refreshLens(view: View, root: View, source: RenderNode) {
        val live = lens as? Lens31 ?: Lens31(optics, softEdges).also {
            // Install before requesting the first real draw. A clipped or transparent parent
            // can defer that draw, and must not trigger another invalidation on every frame.
            lens = it
            view.invalidate()
        }
        live.update(view, root, source, pane, cornerRadius(), density, strong, drawableAlpha)
    }

    private fun connect(view: View): GlassBackdrop {
        val scene = backdrop ?: LiquidGlass.backdropFor(view).also { backdrop = it }
        if (placement == UNRESOLVED) {
            placement = resolvePlacement(view, scene)
            if (placement == LENS) scene.addSurface(view, this)
            else if (placement == AMBIENT) scene.addAmbientSurface(view, this)
        }
        return scene
    }

    override fun onViewAttachedToWindow(view: View) {
        if (!LiquidGlass.isWindowSurface(view)) connect(view)
    }

    override fun onViewDetachedFromWindow(view: View) {
        backdrop?.removeSurface(view, this)
        releaseLens()
        backdrop = null
        placement = UNRESOLVED
    }

    private fun drawCompat(canvas: Canvas, radius: Float, face: Int) {
        paint.style = Paint.Style.FILL
        paint.color = face
        paint.alpha = Color.alpha(face) * drawableAlpha / 255
        canvas.drawPath(path, paint)
        if (softEdges) return
        val stroke = .9f * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = rim
        paint.alpha = Color.alpha(rim) * drawableAlpha / 255
        pane.inset(stroke, stroke)
        val innerRadius = (radius - stroke).coerceAtLeast(0f)
        canvas.drawRoundRect(pane, innerRadius, innerRadius, paint)
        pane.inset(-stroke, -stroke)
        paint.style = Paint.Style.FILL
    }

    override fun getOutline(outline: Outline) {
        val view = target.get()
        if (view == null || !updatePane(view)) return super.getOutline(outline)
        outline.setRoundRect(pane.left.toInt(), pane.top.toInt(), pane.right.toInt(), pane.bottom.toInt(), cornerRadius())
        outline.alpha = 0f
    }

    override fun setAlpha(alpha: Int) { drawableAlpha = alpha.coerceIn(0, 255); invalidateSelf() }
    override fun getAlpha(): Int = drawableAlpha
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    /** A pane-sized RenderNode that references the live backdrop and applies blur + bend as one effect. */
    @RequiresApi(Build.VERSION_CODES.S)
    private class Lens31(private val optics: LiquidGlassOptics, private val softEdges: Boolean) {
        private val node = RenderNode("RetroMusic liquid glass lens")
        private val inverse = Matrix()
        private val recordedInverse = Matrix()
        private val rootPosition = IntArray(2)
        private val viewPosition = IntArray(2)
        private val recordedPane = RectF()
        private var effectWidth = -1
        private var effectHeight = -1
        private var effectRadius = -1f
        private var effectScale = -1f
        private var recordedSource: RenderNode? = null
        private var recordedX = Int.MIN_VALUE
        private var recordedY = Int.MIN_VALUE
        private var margin = 0f
        private var scale = 1f

        fun update(view: View, root: View, source: RenderNode, pane: RectF,
            radius: Float, density: Float, strong: Boolean, alpha: Int) {
            val sigma = (if (strong) optics.controlBlurSigmaDp else optics.blurSigmaDp) * density
            // Extra source around the pane keeps the blur from clamping its own edge.
            margin = ceil(sigma * 3f + (optics.refractionDp + optics.dispersionDp) * density)
            // Blur already removes fine detail. Limit its offscreen buffer instead of running
            // the blur and displacement shader over millions of full-resolution phone pixels.
            scale = minOf(.5f, MAX_LENS_SIZE / maxOf(pane.width() + margin * 2f, pane.height() + margin * 2f))
            val width = ceil((pane.width() + margin * 2f) * scale).toInt()
            val height = ceil((pane.height() + margin * 2f) * scale).toInt()
            node.setPosition(0, 0, width, height)
            node.alpha = alpha / 255f
            val effectChanged = width != effectWidth || height != effectHeight ||
                radius != effectRadius || scale != effectScale
            if (effectChanged) {
                node.setRenderEffect(effect(width, height, margin * scale, pane.width() * scale,
                    pane.height() * scale, radius * scale, density * scale, sigma * scale))
                effectWidth = width
                effectHeight = height
                effectRadius = radius
                effectScale = scale
            }
            root.getLocationInWindow(rootPosition)
            view.getLocationInWindow(viewPosition)
            val x = rootPosition[0] - viewPosition[0]
            val y = rootPosition[1] - viewPosition[1]
            inverse.reset()
            GlassMotion.of(view)?.invertInto(inverse)
            if (!effectChanged && node.hasDisplayList() && source === recordedSource &&
                x == recordedX && y == recordedY && pane == recordedPane && inverse == recordedInverse) return
            val recording = node.beginRecording(width, height)
            try {
                recording.scale(scale, scale)
                recording.translate(margin - pane.left, margin - pane.top)
                // The pane may be moving under GlassMotion; the backdrop stays fixed on screen.
                if (!inverse.isIdentity) recording.concat(inverse)
                recording.translate(x.toFloat(), y.toFloat())
                recording.drawRenderNode(source)
            } finally {
                node.endRecording()
            }
            recordedSource = source
            recordedPane.set(pane)
            recordedInverse.set(inverse)
            recordedX = x
            recordedY = y
        }

        fun draw(canvas: Canvas, view: View, root: View, source: RenderNode, pane: RectF, clip: Path,
            radius: Float, density: Float, strong: Boolean, alpha: Int) {
            update(view, root, source, pane, radius, density, strong, alpha)
            val checkpoint = canvas.save()
            canvas.clipPath(clip)
            canvas.translate(pane.left - margin, pane.top - margin)
            canvas.scale(1f / scale, 1f / scale)
            canvas.drawRenderNode(node)
            canvas.restoreToCount(checkpoint)
        }

        fun release() = node.discardDisplayList()

        private fun effect(width: Int, height: Int, margin: Float, paneWidth: Float, paneHeight: Float, radius: Float,
            density: Float, sigma: Float): RenderEffect {
            // HWUI converts its blur radius to sigma as 0.57735r + 0.5.
            val blurRadius = ((sigma - .5f) / .57735f).coerceAtLeast(.5f)
            val blur = RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || bendUnavailable) return blur
            return try {
                Bend33.effect(blur, width, height, margin, paneWidth, paneHeight, radius, density, optics, softEdges)
            } catch (error: IllegalArgumentException) {
                // A device that rejects AGSL still keeps the supported native blur material.
                bendUnavailable = true
                if (BuildConfig.DEBUG) Log.w(TAG, "AGSL refraction unavailable; using native blur", error)
                blur
            }
        }
    }

    /** Bounded edge refraction; the centre stays optically quiet and the rim separates RGB subtly. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Bend33 {
        private val shader by lazy(LazyThreadSafetyMode.NONE) {
            RuntimeShader(SOURCE).also {
                if (BuildConfig.DEBUG) Log.d(TAG, "AGSL refraction shader compiled")
            }
        }

        fun effect(blur: RenderEffect, width: Int, height: Int, margin: Float, paneWidth: Float, paneHeight: Float,
            radius: Float, density: Float, optics: LiquidGlassOptics, softEdges: Boolean): RenderEffect {
            val bend = shader
            bend.setFloatUniform("pane", margin, margin, margin + paneWidth, margin + paneHeight)
            bend.setFloatUniform("radius", radius)
            bend.setFloatUniform("dp", density)
            val shortSide = minOf(paneWidth, paneHeight)
            bend.setFloatUniform("refraction", minOf(optics.refractionDp * density, shortSide * .24f))
            bend.setFloatUniform("dispersion", minOf(optics.dispersionDp * density, shortSide * .075f))
            bend.setFloatUniform("band", minOf(optics.edgeBandDp * density, shortSide * .38f))
            bend.setFloatUniform("edgeFade", if (softEdges) minOf(4f * density, shortSide * .12f) else 0f)
            bend.setFloatUniform("size", width.toFloat(), height.toFloat())
            return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(bend, "backdrop"), blur)
        }

        private const val SOURCE = LiquidGlassShaders.REFRACTION
    }

    /** Face (glow) and edge (inset highlights) over the wash; shared by lens and clear panes. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Face33 {
        private val shader by lazy(LazyThreadSafetyMode.NONE) {
            RuntimeShader(SOURCE).also {
                if (BuildConfig.DEBUG) Log.d(TAG, "AGSL face shader compiled")
            }
        }
        private val paint = Paint()

        fun draw(canvas: Canvas, area: Rect, pane: RectF, radius: Float, density: Float,
            wash: Int, rim: Int, floating: Boolean, alpha: Int, optics: LiquidGlassOptics) {
            val effect = shader
            effect.setFloatUniform("pane", pane.left, pane.top, pane.right, pane.bottom)
            effect.setFloatUniform("area", area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat())
            effect.setFloatUniform("radius", radius)
            effect.setFloatUniform("dp", density)
            effect.setColorUniform("wash", wash)
            effect.setFloatUniform("rimAlpha", Color.alpha(rim) / 255f)
            effect.setFloatUniform("glow", if (floating) 1f else 0f)
            effect.setFloatUniform("clarity", ((optics.dispersionDp - 1.2f) / 4.2f).coerceIn(0f, 1f))
            paint.shader = effect
            paint.alpha = alpha
            canvas.drawRect(area, paint)
        }

        private const val SOURCE = LiquidGlassShaders.FACE
    }

    companion object {
        private const val TAG = "LiquidGlass"
        const val MIN_RADIUS_DP = 12f
        private const val MAX_LENS_SIZE = 768f
        private const val UNRESOLVED = 0
        private const val LENS = 1
        private const val CLEAR = 2
        private const val AMBIENT = 3
        private var faceUnavailable = false
        private var bendUnavailable = false
    }
}
