package code.name.monkey.retromusic.wrapped

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withSave
import code.name.monkey.retromusic.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.NumberFormat

/** The preview and exported PNG are the same pixels. Never capture the screen or account UI. */
internal object WrappedPoster {
    suspend fun render(context: Context, data: Wrapped, sleeve: Sleeve, name: String) =
        withContext(Dispatchers.Default) {
            val bitmap = Bitmap.createBitmap(1080, 1350, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val pen = TextPaint(Paint.ANTI_ALIAS_FLAG)
            val number = NumberFormat.getIntegerInstance()
            fun line(text: String, x: Float, y: Float, size: Float, width: Float, color: Int, bold: Boolean = false) {
                pen.color = color
                pen.textSize = size
                pen.typeface = Typeface.create(if (bold) "sans-serif-black" else "sans-serif-medium", Typeface.NORMAL)
                canvas.drawText(TextUtils.ellipsize(text, pen, width, TextUtils.TruncateAt.END).toString(), x, y, pen)
            }
            pen.shader = LinearGradient(0f, 1350f, 1080f, 0f, sleeve.ink, sleeve.light, Shader.TileMode.CLAMP)
            canvas.drawPaint(pen)
            pen.shader = null
            canvas.withSave {
                translate(962f, 120f)
                pen.color = sleeve.foil
                repeat(18) {
                    rotate(20f)
                    drawRoundRect(-16f, -237f, 16f, -99f, 16f, 16f, pen)
                }
                pen.color = sleeve.accent
                drawCircle(0f, 0f, 79f, pen)
                pen.color = sleeve.ink
                drawCircle(0f, 0f, 25f, pen)
            }
            line(name, 66f, 100f, 55f, 590f, Color.WHITE, true)
            line(data.year.toString(), 53f, 344f, 280f, 724f, sleeve.accent, true)
            val first = data.topArtists.firstOrNull()?.name ?: data.topTracks.first().title
            line(context.getString(if (data.artists > 0) R.string.wrapped_artist else R.string.wrapped_song),
                68f, 447f, 38f, 925f, Color.WHITE)
            line(first, 64f, 552f, 92f, 945f, Color.WHITE, true)
            pen.color = 0x26ffffff
            canvas.drawRoundRect(52f, 605f, 1028f, 1175f, 60f, 60f, pen)
            line(context.getString(R.string.wrapped_hits), 96f, 689f, 44f, 880f, sleeve.accent, true)
            data.topTracks.forEachIndexed { i, track ->
                val y = 789f + i * 82f
                line((i + 1).toString(), 100f, y, 46f, 68f, sleeve.accent, true)
                line(track.title, 174f, y, 47f, 795f, Color.WHITE, true)
            }
            fun count(label: Int, value: Int) =
                context.resources.getQuantityString(label, value, number.format(value))
            line(context.getString(R.string.wrapped_summary_counts,
                count(R.plurals.wrapped_plays, data.plays),
                count(R.plurals.wrapped_track_count, data.tracks),
                count(R.plurals.wrapped_day_count, data.days)), 66f, 1268f, 36f, 956f, Color.WHITE)
            bitmap
        }

    suspend fun save(context: Context, poster: Bitmap, player: PlayerHistory, year: Int): File =
        withContext(Dispatchers.IO) {
            val directory = File(context.cacheDir, "wrapped").apply { mkdirs() }
            val file = File(directory, "RetroYT-${player.key}-$year.png")
            file.outputStream().buffered().use { check(poster.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            file
        }
}
