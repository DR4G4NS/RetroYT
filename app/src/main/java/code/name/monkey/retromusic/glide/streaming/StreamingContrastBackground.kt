package code.name.monkey.retromusic.glide.streaming

/** Contrast uses the displayed composite; the material itself keeps its translucent alpha. */
internal fun streamingContrastBackground(surface: Int, background: Int): Int {
    val alpha = surface ushr 24
    fun component(shift: Int): Int = (((surface ushr shift) and 255) * alpha +
        ((background ushr shift) and 255) * (255 - alpha)) / 255
    return 0xff000000.toInt() or (component(16) shl 16) or (component(8) shl 8) or component(0)
}
