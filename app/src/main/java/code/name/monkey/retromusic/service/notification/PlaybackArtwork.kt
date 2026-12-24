package code.name.monkey.retromusic.service.notification

import android.graphics.Bitmap

/** Notifications and session metadata outlive Glide targets and must own their pixels. */
internal fun Bitmap.copyForPlayback(): Bitmap = copy(Bitmap.Config.ARGB_8888, false)
