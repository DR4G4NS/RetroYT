package code.name.monkey.retromusic.extensions

import code.name.monkey.retromusic.helper.PlaybackProgress
import com.google.android.material.slider.Slider

fun Slider.setPlaybackProgress(progress: PlaybackProgress) {
    // Reset before shrinking the range so a previous track's position cannot sit above valueTo.
    if (value > progress.sliderMaximum || !value.isFinite()) value = 0f
    // Material invalidates its range even for an identical value. A paused player's periodic
    // progress callback must not redraw the window and all live glass backdrops.
    if (valueFrom != 0f) valueFrom = 0f
    if (valueTo != progress.sliderMaximum) valueTo = progress.sliderMaximum
    val position = progress.positionMillis.toFloat()
    if (value != position) value = position
    if (isEnabled != progress.canSeek) isEnabled = progress.canSeek
}
