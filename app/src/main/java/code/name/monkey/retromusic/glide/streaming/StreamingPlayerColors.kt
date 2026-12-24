package code.name.monkey.retromusic.glide.streaming

import android.graphics.Color
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.glide.RetroGlideExtension.asBitmapPalette
import code.name.monkey.retromusic.glide.palette.BitmapPaletteTarget
import code.name.monkey.retromusic.glide.palette.BitmapPaletteWrapper
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.transition.Transition

/** Use the Glide transcoder's existing palette. Letterboxing often makes the dominant colour black. */
private fun Palette.playerColor(): Int? =
    (vibrantSwatch ?: lightVibrantSwatch ?: darkVibrantSwatch ?: mutedSwatch ?: dominantSwatch)?.rgb

internal fun RequestManager.loadPlayerArtwork(
    model: StreamingArtwork?, target: ImageView, adaptive: Boolean, placeholder: Int, onColor: (Int?) -> Unit
) {
    if (!adaptive || model == null) {
        LiquidGlass.clearArtwork(target)
        loadStreamingArtwork(model, target).placeholder(placeholder).error(placeholder).centerCrop().into(target)
        return
    }
    asBitmapPalette().loadStreamingArtwork(model, target, ambience = true)
        .placeholder(placeholder).error(placeholder).centerCrop().dontAnimate()
        .into(object : BitmapPaletteTarget(target) {
            override fun onResourceReady(resource: BitmapPaletteWrapper, transition: Transition<in BitmapPaletteWrapper>?) {
                super.onResourceReady(resource, transition)
                onColor(resource.palette?.playerColor())
            }
        })
}

internal data class StreamingPlayerColors(val top: Int, val bottom: Int, val accent: Int) {
    val onAccent: Int get() = if (ColorUtils.calculateContrast(Color.WHITE, accent) >=
        ColorUtils.calculateContrast(Color.BLACK, accent)) Color.WHITE else Color.BLACK

    companion object {
        // blendARGB can truncate 254.99998 to 254 even with two opaque inputs.
        // Contrast requires opaque samples. This never changes the glass material.
        private fun blendOpaque(from: Int, to: Int, fraction: Float): Int =
            ColorUtils.setAlphaComponent(ColorUtils.blendARGB(from, to, fraction), 255)

        fun resolve(surface: Int, text: Int, theme: Int, cover: Int?): StreamingPlayerColors {
            val base = ColorUtils.setAlphaComponent(surface, 255)
            if (cover == null || Color.alpha(cover) == 0) {
                return StreamingPlayerColors(base, base, streamingContrastBackground(theme, base))
            }
            val artwork = streamingContrastBackground(cover, base)
            var top = base
            for (step in 10 downTo 0) {
                top = blendOpaque(base, artwork, step * .044f)
                if (ColorUtils.calculateContrast(text, top) >= 7.0) break
            }
            val bottom = blendOpaque(base, top, .38f)
            var tint = artwork
            for (step in 0..20) {
                tint = blendOpaque(artwork, text, step / 20f)
                if (ColorUtils.calculateContrast(tint, top) >= 4.5 &&
                    ColorUtils.calculateContrast(tint, bottom) >= 4.5) break
            }
            return StreamingPlayerColors(top, bottom, tint)
        }
    }
}
