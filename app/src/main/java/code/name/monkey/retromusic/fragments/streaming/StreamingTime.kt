package code.name.monkey.retromusic.fragments.streaming

import android.content.Context
import code.name.monkey.retromusic.R

internal fun formatStreamingTime(context: Context, milliseconds: Long): String {
    if (milliseconds < 0L) return context.getString(R.string.streaming_duration_unknown)
    val seconds = milliseconds / 1000L
    return context.getString(R.string.streaming_duration_format, seconds / 60L, seconds % 60L)
}
