package code.name.monkey.retromusic.util.theme

import android.graphics.RecordingCanvas
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.Build
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap

/**
 * One bounded, GPU-only backdrop for all floating panes in a window. Containers are traversed
 * explicitly: ViewGroup.draw would replay cached glass nodes and let EdgeEffect stretch this
 * shared RenderNode, rather than just its scrolling content. Leaf views retain their real drawing.
 */
internal class GlassBackdrop(root: View) : View.OnAttachStateChangeListener,
    ViewTreeObserver.OnPreDrawListener {
    private val owner = WeakReference(root)
    private val power = root.context.getSystemService<PowerManager>()
    private class Surface(view: View, drawable: LiquidGlassDrawable) {
        val view = WeakReference(view)
        val drawable = WeakReference(drawable)
        fun get(): View? = view.get()?.takeIf { drawable.get() != null }
    }
    private val overlays = ArrayList<Surface>()
    private val ambientSurfaces = ArrayList<Surface>()
    private val overlaySet: MutableSet<View> = Collections.newSetFromMap(IdentityHashMap())
    private val ordered = ArrayList<View>()
    private val visibleBounds = Rect()
    private val outline = Outline()
    private val outlineBounds = Rect()
    private val outlinePath = Path()
    private val ambientTransform = Matrix()
    private val sourceTransform = Matrix()
    private var live: Live29? = null
    private var ambient: Ambient31? = null
    private var observing = false
    private var wasSupported = false
    var recording = false
        private set

    val root: View? get() = owner.get()
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        power?.isPowerSaveMode != true && owner.get()?.isHardwareAccelerated == true

    init {
        root.addOnAttachStateChangeListener(this)
        if (root.isAttachedToWindow) onViewAttachedToWindow(root)
    }

    /** Floating panes are omitted from content capture so they cannot sample themselves. */
    fun addSurface(view: View, drawable: LiquidGlassDrawable) {
        overlays.removeAll { it.get() == null }
        if (overlays.none { it.get() === view }) overlays.add(Surface(view, drawable))
        invalidate()
    }

    /** Cards keep their content in the backdrop; registration only updates their ambient crop. */
    fun addAmbientSurface(view: View, drawable: LiquidGlassDrawable) {
        ambientSurfaces.removeAll { it.get() == null }
        if (ambientSurfaces.none { it.get() === view }) ambientSurfaces.add(Surface(view, drawable))
        invalidate()
    }

    fun removeSurface(view: View, drawable: LiquidGlassDrawable) {
        val removedOverlay = overlays.removeAll { it.get() == null || (it.get() === view && it.drawable.get() === drawable) }
        val removedAmbient = ambientSurfaces.removeAll { it.get() == null || (it.get() === view && it.drawable.get() === drawable) }
        if (removedOverlay) {
            // The next pre-draw can be skipped while remaining panes are hidden. Do not retain
            // the detached fragment through the previous exclusion set or display list.
            overlaySet.clear()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) live?.node?.discardDisplayList()
            if (overlays.isEmpty()) live = null
        }
        if (removedOverlay || removedAmbient) invalidate()
    }

    /** A lens may only sample a recording that provably skipped its own pane (no RenderNode cycle). */
    fun isExcluded(view: View) = view in overlaySet

    fun invalidate() {
        // Registration can happen while the first frame is drawing. A deferred invalidation
        // survives that traversal, so stationary bottom controls get a lens immediately too.
        owner.get()?.postInvalidateOnAnimation()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun contentNode(): RenderNode? = live?.node?.takeIf { it.hasDisplayList() }

    /**
     * Content cards refract only the shared window ambience. It contains no views or glass,
     * so they remain in the bars' content capture and can never sample themselves recursively.
     * The same background node is reused until artwork, bounds or its wash changes.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun ambientNode(): RenderNode? {
        val root = owner.get() ?: return null
        val source = ambientRoot(root) ?: return null
        val background = source.background as GlassAmbientDrawable
        if (root.width <= 0 || root.height <= 0) return null
        background.setBounds(0, 0, source.width, source.height)
        transformAmbient(source, root)
        val holder = ambient ?: Ambient31().also { ambient = it }
        return holder.update(background, root.width, root.height, ambientTransform)
    }

    /** Full-height dialog ambience lives above the moving sheet, in the stationary window host. */
    private fun ambientRoot(root: View): View? {
        var current: View? = root
        while (current != null) {
            if (current.background is GlassAmbientDrawable) return current
            current = current.parent as? View
        }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun transformAmbient(source: View, root: View) {
        ambientTransform.reset()
        if (source === root) return
        sourceTransform.reset()
        root.transformMatrixToGlobal(sourceTransform)
        if (!sourceTransform.invert(ambientTransform)) ambientTransform.reset()
        sourceTransform.reset()
        source.transformMatrixToGlobal(sourceTransform)
        ambientTransform.setConcat(ambientTransform, sourceTransform)
    }

    override fun onPreDraw(): Boolean {
        val view = owner.get() ?: return true
        val enabled = supported
        if (enabled != wasSupported) {
            wasSupported = enabled
            overlays.forEach {
                it.drawable.get()?.releaseLens()
                it.get()?.invalidate()
            }
            ambientSurfaces.forEach {
                it.drawable.get()?.releaseLens()
                it.get()?.invalidate()
            }
        }
        if (!enabled || !view.isShown || view.width <= 0 || view.height <= 0) return true
        overlays.removeAll { it.get() == null }
        ambientSurfaces.removeAll { it.get() == null }
        val hasVisibleOverlay = overlays.any { it.get()?.let(::isVisible) == true }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (hasVisibleOverlay) recordContent()
            // Existing display lists reference these RenderNodes. Updating them before the
            // current draw refreshes the lenses without scheduling another traversal. A timer
            // or invalidating every pane here would turn an idle screen into a redraw loop.
            overlays.forEach { surface ->
                surface.get()?.takeIf(::isVisible)?.let { surface.drawable.get()?.refreshBackdrop(this) }
            }
            // A RecyclerView can move a cached child display list without calling onDraw.
            // Refresh its coordinates even when no toolbar/navigation lens is visible.
            ambientSurfaces.forEach { surface ->
                surface.get()?.takeIf(::isVisible)?.let { surface.drawable.get()?.refreshAmbient(this) }
            }
        }
        return true
    }

    private fun isVisible(view: View): Boolean {
        if (!view.isShown || !view.getGlobalVisibleRect(visibleBounds)) return false
        var ancestor: View? = view
        while (ancestor != null) {
            // A collapsed player keeps its full hierarchy VISIBLE, but fades the container
            // to zero. isShown alone would still refresh panes that are never drawn.
            if (ancestor.alpha <= 0f) return false
            ancestor = ancestor.parent as? View
        }
        return true
    }

    @RequiresApi(Build.VERSION_CODES.S)
    internal fun recordContent() {
        val root = owner.get() ?: return
        overlaySet.clear()
        overlays.forEach { surface ->
            val overlay = surface.get() ?: return@forEach
            // A pane leaving through a transition keeps drawing with a null parent; anything not
            // reachable from the root could be recorded inside the backdrop, so its lens is dropped.
            if (!overlay.isAttachedToWindow || !connected(overlay, root)) {
                surface.drawable.get()?.releaseLens()
                return@forEach
            }
            overlaySet.add(overlay)
        }
        val holder = live ?: Live29().also { live = it }
        val node = holder.node
        node.setPosition(0, 0, root.width, root.height)
        val canvas = node.beginRecording(root.width, root.height)
        recording = true
        try { draw(root, canvas, isRoot = true) } finally {
            recording = false
            node.endRecording()
            ordered.clear()
        }
    }

    /** Never call ViewGroup.draw here; Android's overscroll mutates the recording canvas's node. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun draw(view: View, canvas: RecordingCanvas, isRoot: Boolean) {
        if (view.visibility != View.VISIBLE || view.alpha <= 0f || view in overlaySet) return
        val checkpoint = canvas.save()
        if (!isRoot) {
            canvas.translate(view.left.toFloat(), view.top.toFloat())
            view.animationMatrix?.let(canvas::concat)
            val matrix = view.matrix
            if (!matrix.isIdentity) canvas.concat(matrix)
        }
        if ((view !is ViewGroup || view.clipChildren) &&
            canvas.quickReject(0f, 0f, view.width.toFloat(), view.height.toFloat())) {
            canvas.restoreToCount(checkpoint)
            return
        }
        val layer = if (view.alpha < 1f) canvas.saveLayerAlpha(null,
            (view.alpha * 255).toInt()) else -1
        view.clipBounds?.let { canvas.clipRect(it) }
        // Match the RenderNode mask normally applied by ViewGroup.drawChild. This keeps
        // artwork inside a round card round in the backdrop, including its first frame.
        view.background?.setBounds(0, 0, view.width, view.height)
        if (view.clipToOutline) {
            outline.setEmpty()
            view.outlineProvider?.getOutline(view, outline)
            if (outline.getRect(outlineBounds)) {
                outlinePath.reset()
                val radius = outline.radius.coerceAtLeast(0f)
                outlinePath.addRoundRect(outlineBounds.left.toFloat(), outlineBounds.top.toFloat(),
                    outlineBounds.right.toFloat(), outlineBounds.bottom.toFloat(), radius, radius, Path.Direction.CW)
                canvas.clipPath(outlinePath)
            }
        }
        if (view is ViewGroup) {
            if (isRoot && view.background !is GlassAmbientDrawable) {
                ambientRoot(view)?.let { source ->
                    val background = source.background as GlassAmbientDrawable
                    background.setBounds(0, 0, source.width, source.height)
                    transformAmbient(source, view)
                    val backdrop = canvas.save()
                    canvas.concat(ambientTransform)
                    background.draw(canvas)
                    canvas.restoreToCount(backdrop)
                }
            }
            view.background?.draw(canvas)
            if (view is GlassMaterialCardView) view.drawGlass(canvas)
            val children = canvas.save()
            if (view.clipChildren) canvas.clipRect(0, 0, view.width, view.height)
            if (view.clipToPadding) canvas.clipRect(view.paddingLeft, view.paddingTop,
                view.width - view.paddingRight, view.height - view.paddingBottom)
            canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            val start = ordered.size
            for (index in 0 until view.childCount) ordered.add(view.getChildAt(view.getChildDrawingOrder(index)))
            // Preserve drawing order at equal Z; only currently visible children are recorded.
            ordered.subList(start, ordered.size).sortBy { it.z }
            val end = ordered.size
            for (index in start until end) draw(ordered[index], canvas, isRoot = false)
            while (ordered.size > start) ordered.removeAt(ordered.size - 1)
            canvas.restoreToCount(children)
            view.foreground?.draw(canvas)
        } else {
            canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            view.draw(canvas)
        }
        if (layer != -1) canvas.restoreToCount(layer)
        canvas.restoreToCount(checkpoint)
    }

    private fun connected(view: View, root: View): Boolean {
        var parent = view.parent
        while (parent is View) {
            if (parent === root) return true
            parent = parent.parent
        }
        return false
    }

    override fun onViewAttachedToWindow(view: View) {
        if (observing) return
        observing = true
        view.viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onViewDetachedFromWindow(view: View) {
        if (view.viewTreeObserver.isAlive) {
            view.viewTreeObserver.removeOnPreDrawListener(this)
        }
        observing = false
        overlaySet.clear()
        ordered.clear()
        overlays.forEach { it.drawable.get()?.releaseLens() }
        ambientSurfaces.forEach { it.drawable.get()?.releaseLens() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) live?.node?.discardDisplayList()
        live = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ambient?.node?.discardDisplayList()
        ambient = null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private class Live29 { val node = RenderNode("RetroMusic live glass backdrop") }

    @RequiresApi(Build.VERSION_CODES.S)
    private class Ambient31 {
        val node = RenderNode("RetroMusic shared glass ambience")
        private var background: GlassAmbientDrawable? = null
        private var generation = -1L
        private val recordedTransform = Matrix()
        fun update(drawable: GlassAmbientDrawable, width: Int, height: Int, transform: Matrix): RenderNode {
            if (drawable === background && generation == drawable.generation && transform == recordedTransform &&
                node.width == width && node.height == height && node.hasDisplayList()) return node
            node.setPosition(0, 0, width, height)
            val canvas = node.beginRecording(width, height)
            try {
                canvas.concat(transform)
                drawable.draw(canvas)
            } finally { node.endRecording() }
            background = drawable
            generation = drawable.generation
            recordedTransform.set(transform)
            return node
        }
    }
}
