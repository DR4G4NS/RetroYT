package code.name.monkey.retromusic.util.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import androidx.annotation.RequiresApi

/** Copies during the loader callback: no drawable/bitmap lease survives from Glide into our material. */
internal object GlassArtworkSnapshot {
    data class Snapshot(val bitmap: Bitmap, val softened: Bitmap)

    fun copy(source: Drawable?): Snapshot? = copyBitmap(source)?.let { Snapshot(it, soften(it)) }

    private fun copyBitmap(source: Drawable?): Bitmap? {
        if (source == null) return null
        val bitmap = (source as? BitmapDrawable)?.bitmap
        if (bitmap?.isRecycled == true) return null
        val width = (bitmap?.width ?: source.intrinsicWidth).coerceAtLeast(1)
        val height = (bitmap?.height ?: source.intrinsicHeight).coerceAtLeast(1)
        val scale = minOf(128f / width, 128f / height, 1f)
        val targetWidth = (width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (height * scale).toInt().coerceAtLeast(1)
        val drawable = source.constantState?.newDrawable()?.mutate() ?: source
        val originalBounds = Rect(drawable.bounds)
        try {
            drawable.setBounds(0, 0, targetWidth, targetHeight)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap?.config == Bitmap.Config.HARDWARE) {
                // Copy directly into a tiny GPU buffer, never a full-resolution hardware readback.
                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Native29.copy(drawable, targetWidth, targetHeight)
                } else null
            }
            // Always allocate our own bitmap, including sources already smaller than 128 px.
            return Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888).also { owned ->
                val canvas = Canvas(owned)
                if (bitmap != null) {
                    canvas.drawBitmap(bitmap, null, Rect(0, 0, targetWidth, targetHeight),
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                } else drawable.draw(canvas)
            }
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: IllegalStateException) {
            return null
        } finally {
            drawable.bounds = originalBounds
        }
    }

    /** Prepared once in the loader callback; software/power-saving draws never stretch raw pixels. */
    private fun soften(bitmap: Bitmap): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        var pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        // Blur premultiplied channels so a transparent cover cannot acquire a coloured halo.
        for (index in pixels.indices) {
            val color = pixels[index]
            val alpha = Color.alpha(color)
            pixels[index] = Color.argb(alpha, Color.red(color) * alpha / 255,
                Color.green(color) * alpha / 255, Color.blue(color) * alpha / 255)
        }
        val radius = (minOf(width, height) * .055f).toInt().coerceAtLeast(1)
        repeat(3) {
            pixels = blurAxis(pixels, width, height, radius, horizontal = true)
            pixels = blurAxis(pixels, width, height, radius, horizontal = false)
        }
        for (index in pixels.indices) {
            val color = pixels[index]
            val alpha = Color.alpha(color)
            pixels[index] = if (alpha == 0) Color.TRANSPARENT else Color.argb(alpha,
                (Color.red(color) * 255 / alpha).coerceAtMost(255),
                (Color.green(color) * 255 / alpha).coerceAtMost(255),
                (Color.blue(color) * 255 / alpha).coerceAtMost(255))
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun blurAxis(pixels: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean): IntArray {
        val result = IntArray(pixels.size)
        val length = if (horizontal) width else height
        val lines = if (horizontal) height else width
        val count = radius * 2 + 1
        for (line in 0 until lines) {
            fun pixel(position: Int): Int {
                val bounded = position.coerceIn(0, length - 1)
                return pixels[if (horizontal) line * width + bounded else bounded * width + line]
            }
            var alpha = 0
            var red = 0
            var green = 0
            var blue = 0
            fun add(color: Int, sign: Int) {
                alpha += Color.alpha(color) * sign
                red += Color.red(color) * sign
                green += Color.green(color) * sign
                blue += Color.blue(color) * sign
            }
            for (offset in -radius..radius) add(pixel(offset), 1)
            for (position in 0 until length) {
                val index = if (horizontal) line * width + position else position * width + line
                result[index] = Color.argb(alpha / count, red / count, green / count, blue / count)
                add(pixel(position - radius), -1)
                add(pixel(position + radius + 1), 1)
            }
        }
        return result
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object Native29 {
        fun copy(drawable: Drawable, width: Int, height: Int): Bitmap? {
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
            val hardware = HardwareRenderer()
            val node = RenderNode("RetroMusic owned artwork snapshot")
            try {
                hardware.setOpaque(false)
                hardware.setSurface(reader.surface)
                hardware.setContentRoot(node)
                node.setPosition(0, 0, width, height)
                val recording = node.beginRecording()
                recording.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                drawable.draw(recording)
                node.endRecording()
                hardware.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                val image = reader.acquireLatestImage() ?: return null
                return try {
                    image.hardwareBuffer?.use { buffer ->
                        // This readback is bounded to 128 px and finishes while Glide owns the
                        // resource. The software copy also supports the precomputed fallback.
                        Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))?.let { wrapped ->
                            try { wrapped.copy(Bitmap.Config.ARGB_8888, false) } finally { wrapped.recycle() }
                        }
                    }
                } finally { image.close() }
            } finally {
                hardware.destroy()
                reader.close()
                node.discardDisplayList()
            }
        }
    }
}
