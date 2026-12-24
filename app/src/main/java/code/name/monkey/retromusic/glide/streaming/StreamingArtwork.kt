package code.name.monkey.retromusic.glide.streaming

import androidx.media3.common.MediaItem
import android.view.View
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.util.theme.LiquidGlass
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.toLibraryTrack
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import android.graphics.drawable.Drawable
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import code.name.monkey.retromusic.glide.palette.BitmapPaletteWrapper
import code.name.monkey.retromusic.R

/** The recording, rather than an expiring/resized CDN URL, owns an offline cover. */
data class StreamingArtwork(val identity: String, val remoteUrl: String?, val localUri: String? = null,
    val networkToken: Long = Long.MIN_VALUE) {
    val cacheKey: String get() = "retroyt-cover-v3:$identity"
    val requestKey: String get() = "retroyt-glide-cover-v4:$identity:$networkToken"

    /** Connectivity changes invalidate a low quality in-memory result without fragmenting disk files. */
    fun forContext(context: Context): StreamingArtwork = copy(networkToken = runCatching {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork
        if (network != null && connectivity.getNetworkCapabilities(network)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) network.networkHandle else 0L
    }.getOrDefault(0L))

    companion object {
        fun track(track: StreamingTrack) = StreamingArtwork("track:${track.id}", track.thumbnailUrl)

        fun media(item: MediaItem): StreamingArtwork {
            val source = item.toLibraryTrack()
            val art = item.mediaMetadata.artworkUri?.toString()
            return StreamingArtwork(source?.let { "track:${it.id}" }
                ?: "local:${item.mediaId}:${item.mediaMetadata.title}:${item.mediaMetadata.artist}",
                source?.thumbnailUrl ?: art?.takeIf { it.startsWith("https://") },
                art?.takeIf { it.startsWith("content://") || it.startsWith("file://") }
                    ?: item.mediaId.takeIf { it.startsWith("content://") })
        }
    }
}

/** The final cache-only request preserves artwork cached by older RetroYT versions, too. */
fun <T> RequestBuilder<T>.loadStreamingArtwork(artwork: StreamingArtwork?, backdrop: View? = null,
    ambience: Boolean = false): RequestBuilder<T> {
    if (backdrop != null) refreshGlassBackdrop(backdrop, ambience)
    val prepared = if (artwork != null && artwork.networkToken == Long.MIN_VALUE) artwork.forContext(App.getContext()) else artwork
    val legacy = artwork?.remoteUrl?.takeIf { it.startsWith("https://") }
        ?.let { clone().load(it).onlyRetrieveFromCache(true).error(R.drawable.default_audio_art) }
    // The bounded persistent cache owns source bytes and their physical resolution. A second,
    // unversioned Glide DATA entry would hide a successful upgrade behind an old 120 px cover.
    return load(prepared).diskCacheStrategy(DiskCacheStrategy.NONE).apply { if (legacy != null) error(legacy) }
}

fun RequestManager.loadStreamingArtwork(artwork: StreamingArtwork?, backdrop: View? = null,
    ambience: Boolean = false): RequestBuilder<Drawable> = asDrawable().loadStreamingArtwork(artwork, backdrop, ambience)

fun <T> RequestBuilder<T>.refreshGlassBackdrop(view: View, ambience: Boolean = false): RequestBuilder<T> =
    listener(object : RequestListener<T> {
        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<T>?, isFirstResource: Boolean): Boolean {
            // A request or a sheet is temporary; the playback owner clears ambience when its
            // queue is actually empty. Keep the last cover while offline/retrying a new one.
            return false
        }
        override fun onResourceReady(resource: T?, model: Any?, target: Target<T>?,
            dataSource: DataSource?, isFirstResource: Boolean): Boolean {
            // Glass copies its small owned snapshot while Glide's resource lease is still valid.
            if (ambience) {
                val drawable = when (resource) {
                    is Drawable -> resource
                    is Bitmap -> BitmapDrawable(view.resources, resource)
                    is BitmapPaletteWrapper -> BitmapDrawable(view.resources, resource.bitmap)
                    else -> null
                }
                LiquidGlass.setArtwork(view, drawable)
            }
            view.post {
                if (view.isAttachedToWindow) {
                    LiquidGlass.invalidateBackdrop(view)
                }
            }
            return false
        }
    })
