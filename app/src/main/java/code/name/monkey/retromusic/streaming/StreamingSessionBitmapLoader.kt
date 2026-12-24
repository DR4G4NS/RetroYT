package code.name.monkey.retromusic.streaming

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import code.name.monkey.retromusic.glide.streaming.loadStreamingArtwork
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.FutureTarget
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException

internal const val STREAMING_ARTWORK_TRACK_ID = "retroyt.artwork_track_id"

/** System media cards use the same bounded, offline-capable artwork pipeline as the app. */
@OptIn(UnstableApi::class)
internal class StreamingSessionBitmapLoader(context: Context) : BitmapLoader {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastModel: Any? = null
    private var lastFuture: SettableFuture<Bitmap>? = null
    private var closed = false

    override fun supportsMimeType(mimeType: String) = Util.isBitmapFactorySupportedMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = load(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val value = uri.toString()
        val local = value.takeIf { uri.scheme == "content" || uri.scheme == "file" }
        return load(StreamingArtwork("uri:$value", value.takeIf(StreamingUrls::isHttps), local).forContext(context))
    }

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
        metadata.artworkData?.let { return decodeBitmap(it) }
        val trackId = (metadata.extras?.getString(STREAMING_ARTWORK_TRACK_ID)
            ?: metadata.extras?.getString(DOWNLOADED_VIDEO_SOURCE_ID))?.takeIf(StreamingUrls::isVideoId)
        val uri = metadata.artworkUri?.toString()
        if (trackId == null) return metadata.artworkUri?.let(::loadBitmap)
        val remote = metadata.extras?.getString(DOWNLOADED_VIDEO_SOURCE_ARTWORK)?.takeIf(StreamingUrls::isHttps)
            ?: uri?.takeIf(StreamingUrls::isHttps)
        return load(StreamingArtwork("track:$trackId", remote,
            uri?.takeIf { it.startsWith("content://") || it.startsWith("file://") }).forContext(context))
    }

    @Synchronized private fun load(model: Any): ListenableFuture<Bitmap> {
        if (closed) return Futures.immediateCancelledFuture()
        val same = if (model is ByteArray && lastModel is ByteArray) model.contentEquals(lastModel as ByteArray)
            else model == lastModel
        lastFuture?.takeIf { same && !it.isCancelled }?.let { cached ->
            if (!cached.isDone) return cached
            // A transient network/decode failure must not poison this track's future forever.
            try { cached.get(); return cached } catch (_: Exception) { }
        }
        // Only the current media card owns a pending request. A track change cancels its predecessor.
        lastFuture?.takeUnless { it.isDone }?.cancel(true)
        val result = SettableFuture.create<Bitmap>()
        lastModel = model
        lastFuture = result
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var requests: RequestManager? = null
            var target: FutureTarget<Bitmap>? = null
            try {
                val manager = Glide.with(context)
                requests = manager
                val request = manager.asBitmap().disallowHardwareConfig().fitCenter()
                val pending = (if (model is StreamingArtwork) request.loadStreamingArtwork(model)
                    else request.load(model)).submit(512, 512)
                target = pending
                val bitmap = runInterruptible { pending.get() }
                // Media3 retains the result after Glide's target is cleared. Give the session
                // its own small bitmap so pool reuse cannot corrupt lock-screen artwork.
                val owned = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw IOException("Cannot copy session artwork")
                if (!result.set(owned)) owned.recycle()
            } catch (cancelled: CancellationException) {
                result.cancel(false)
                throw cancelled
            } catch (failure: Exception) {
                result.setException(failure)
            } finally {
                target?.let { requests?.clear(it) }
            }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        job.invokeOnCompletion { failure ->
            if (failure is CancellationException) result.cancel(false)
            else if (failure != null) result.setException(failure)
        }
        job.start()
        return result
    }

    @Synchronized fun close() {
        closed = true
        lastFuture?.cancel(true)
        lastFuture = null
        lastModel = null
        scope.cancel()
    }
}
