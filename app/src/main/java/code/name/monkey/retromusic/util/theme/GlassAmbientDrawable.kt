package code.name.monkey.retromusic.util.theme

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PowerManager
import android.view.View
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import code.name.monkey.retromusic.R
import java.lang.ref.WeakReference
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Album colours provide the glass's backdrop without any extra network request or bitmap decode. */
internal class GlassAmbientDrawable(view: View, private val translucent: Boolean = false,
    colors: IntArray = intArrayOf(LiquidGlass.materialColor(view.context, R.color.glass_glow),
        LiquidGlass.materialColor(view.context, R.color.glass_background),
        LiquidGlass.materialColor(view.context, R.color.glass_tint))) : Drawable() {
    private val resources = view.resources
    private val base = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors)
    private val density = view.resources.displayMetrics.density
    private val power = view.context.getSystemService<PowerManager>()
    private var artwork: Drawable? = null
    private var compatibleArtwork: Drawable? = null
    private var inheritedArtwork = false
    private val mirrors = ArrayList<WeakReference<GlassAmbientDrawable>>()
    internal var artworkSnapshot: GlassArtworkSnapshot.Snapshot? = null
        private set
    private var frost: Ambient31? = null
    private var windowWash: ColorDrawable? = null
    internal var generation = 0L
        private set

    /** A full-height sheet owns the ambience, including the status/gesture inset areas. */
    fun useAsWindowSurface(color: Int) {
        if (!translucent || windowWash?.color == color) return
        windowWash = ColorDrawable(color).apply { bounds = this@GlassAmbientDrawable.bounds }
        generation++
        invalidateSelf()
    }

    /** The activity already paints album colour behind a translucent player window. */
    fun inheritArtworkFromWindow() {
        if (!translucent || inheritedArtwork) return
        inheritedArtwork = true
        generation++
        frost = null
        invalidateSelf()
    }

    /** The caller owns this small snapshot; separate windows can safely share its pixels. */
    fun setArtworkSnapshot(snapshot: GlassArtworkSnapshot.Snapshot?) {
        if (artworkSnapshot === snapshot) return
        artworkSnapshot = snapshot
        artwork = snapshot?.let { owned ->
            // Enough album colour for clear glass to read as glass, still a quiet backdrop for text.
            BitmapDrawable(resources, owned.bitmap).apply { alpha = 72; isFilterBitmap = true }
        }
        compatibleArtwork = snapshot?.let { BitmapDrawable(resources, it.softened).apply {
            alpha = 72; isFilterBitmap = true
        } }
        frost = null
        onBoundsChange(bounds)
        invalidateSelf()
        mirrors.removeAll { it.get() == null }
        mirrors.forEach { it.get()?.setArtworkSnapshot(snapshot) }
    }

    /** New windows inherit the current cover and future changes without owning a Glide lease. */
    fun mirrorArtworkTo(target: GlassAmbientDrawable) {
        if (target === this) return
        mirrors.removeAll { it.get() == null }
        if (mirrors.none { it.get() === target }) mirrors.add(WeakReference(target))
        target.setArtworkSnapshot(artworkSnapshot)
    }
    override fun onBoundsChange(bounds: Rect) {
        generation++
        frost = null
        base.bounds = bounds
        windowWash?.bounds = bounds
        val art = artwork ?: return
        val width = art.intrinsicWidth.coerceAtLeast(1)
        val height = art.intrinsicHeight.coerceAtLeast(1)
        val scale = max(bounds.width().toFloat() / width, bounds.height().toFloat() / height)
        val scaledWidth = ceil(width * scale).toInt()
        val scaledHeight = ceil(height * scale).toInt()
        val left = bounds.left + (bounds.width() - scaledWidth) / 2
        val top = bounds.top + (bounds.height() - scaledHeight) / 2
        art.setBounds(left, top, left + scaledWidth, top + scaledHeight)
        compatibleArtwork?.bounds = art.bounds
    }
    override fun draw(canvas: Canvas) {
        if (!translucent) base.draw(canvas) else windowWash?.draw(canvas)
        if (inheritedArtwork) return
        val art = artwork ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated && power?.isPowerSaveMode != true) {
            val material = frost ?: Ambient31().also { frost = it }
            material.draw(canvas, bounds, art, 36f * density)
        } else compatibleArtwork?.draw(canvas)
    }
    override fun setAlpha(alpha: Int) {
        if (base.alpha == alpha && (windowWash == null || windowWash?.alpha == alpha)) return
        base.alpha = alpha
        windowWash?.alpha = alpha
        generation++
        invalidateSelf()
    }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        base.colorFilter = colorFilter
        windowWash?.colorFilter = colorFilter
        generation++
        invalidateSelf()
    }
    @Deprecated("Deprecated in Java") override fun getOpacity() =
        if (translucent) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE

    @RequiresApi(Build.VERSION_CODES.S)
    private class Ambient31 {
        private val node = RenderNode("RetroMusic album ambience")
        private var recorded = false
        private var scaleX = 1f
        private var scaleY = 1f
        fun draw(canvas: Canvas, bounds: Rect, art: Drawable, blur: Float) {
            if (bounds.isEmpty) return
            if (!recorded) {
                val scale = minOf(192f / bounds.width(), 384f / bounds.height(), 1f)
                val width = (bounds.width() * scale).roundToInt().coerceAtLeast(1)
                val height = (bounds.height() * scale).roundToInt().coerceAtLeast(1)
                // Invert the actual integer buffer, not the ideal ratio. A fractional texel lost
                // at 1440 x 3168 otherwise exposes five pixels of bare gradient at the right.
                scaleX = width.toFloat() / bounds.width()
                scaleY = height.toFloat() / bounds.height()
                node.setPosition(0, 0, width, height)
                node.setRenderEffect(RenderEffect.createBlurEffect(blur * scaleX, blur * scaleY, Shader.TileMode.CLAMP))
                val recording = node.beginRecording()
                recording.scale(scaleX, scaleY)
                recording.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
                art.draw(recording)
                node.endRecording()
                recorded = true
            }
            val checkpoint = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(1f / scaleX, 1f / scaleY)
            canvas.drawRenderNode(node)
            canvas.restoreToCount(checkpoint)
        }
    }
}
