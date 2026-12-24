package code.name.monkey.retromusic.streaming.jam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.preference.PreferenceManager
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.USER_NAME
import code.name.monkey.retromusic.glide.RetroGlideExtension
import code.name.monkey.retromusic.glide.RetroGlideExtension.userProfileOptions
import com.bumptech.glide.Glide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

internal data class JamProfile(val name: String, val avatar: ByteArray) {
    override fun equals(other: Any?) = other is JamProfile && name == other.name && avatar.contentEquals(other.avatar)
    override fun hashCode() = 31 * name.hashCode() + avatar.contentHashCode()
}

/** A session shares only the existing Retro profile name and a small re-encoded thumbnail. */
internal suspend fun loadJamProfile(context: Context): JamProfile = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val name = PreferenceManager.getDefaultSharedPreferences(app)
        .getString(USER_NAME, null).orEmpty().filterNot(Char::isISOControl).trim().take(40)
        .ifEmpty { app.getString(R.string.jam_member_default).take(40) }
    val model = RetroGlideExtension.getUserModel()
    if (!model.isFile) return@withContext JamProfile(name, byteArrayOf())
    val requests = Glide.with(app)
    val target = requests.asBitmap().load(model).userProfileOptions(model, app)
        .disallowHardwareConfig().centerCrop().submit(JAM_AVATAR_SIZE, JAM_AVATAR_SIZE)
    val avatar = try {
        val bitmap = runInterruptible { target.get(5, TimeUnit.SECONDS) }
        // Encode while the target still leases the bitmap from Glide. Never recycle its pixels.
        val output = ByteArrayOutputStream(JAM_AVATAR_MAX_BYTES)
        var encoded = byteArrayOf()
        for (quality in intArrayOf(84, 68, 48)) {
            output.reset()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output) &&
                output.size() <= JAM_AVATAR_MAX_BYTES) {
                encoded = output.toByteArray()
                break
            }
        }
        encoded.takeIf(::validJamAvatar) ?: byteArrayOf()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A removed/corrupt local image does not prevent joining; the UI uses the account icon.
        byteArrayOf()
    } finally {
        requests.clear(target)
    }
    JamProfile(name, avatar)
}

/** Bounds-only validation; call on IO before accepting a peer's image, before any full decode. */
internal fun validJamAvatar(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return true
    if (bytes.size !in 4..JAM_AVATAR_MAX_BYTES || bytes[0] != 0xFF.toByte() ||
        bytes[1] != 0xD8.toByte()) return false
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..JAM_AVATAR_SIZE &&
        bounds.outHeight in 1..JAM_AVATAR_SIZE
}

internal const val JAM_AVATAR_SIZE = 96
internal const val JAM_AVATAR_MAX_BYTES = 16 * 1024
