package code.name.monkey.retromusic.glide.streaming

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import code.name.monkey.retromusic.streaming.downloads.StreamingOfflineMetadata
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** Glide owns cancellation, decoding, reuse and disk IO for all RetroYT image surfaces. */
class StreamingArtworkLoader private constructor(
    private val context: Context,
    private val cache: StreamingArtworkCache,
    private val client: OkHttpClient
) : ModelLoader<StreamingArtwork, InputStream> {
    override fun handles(model: StreamingArtwork) = true
    override fun buildLoadData(model: StreamingArtwork, width: Int, height: Int, options: Options) =
        ModelLoader.LoadData(ObjectKey(model.requestKey), Fetcher(context, cache, client, model))

    class Factory(context: Context) : ModelLoaderFactory<StreamingArtwork, InputStream> {
        private val context = context.applicationContext
        private val cache = StreamingArtworkCache(File(this.context.filesDir, "retroyt-artwork-v3"))
        private val client = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<StreamingArtwork, InputStream> =
            StreamingArtworkLoader(context, cache, client)
        override fun teardown() = Unit
    }

    private class Fetcher(
        val context: Context, val cache: StreamingArtworkCache, val client: OkHttpClient,
        val model: StreamingArtwork
    ) : DataFetcher<InputStream> {
        @Volatile private var cancelled = false
        @Volatile private var call: Call? = null
        private var stream: InputStream? = null
        private var source = DataSource.LOCAL

        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            try {
                val downloaded = model.identity.takeIf { it.startsWith("track:") }
                    ?.substringAfter("track:")?.let { runCatching { StreamingOfflineMetadata.artworkForTrack(context, it) }.getOrNull() }
                val ownedLocal = model.localUri?.let { runCatching { StreamingOfflineMetadata.artworkForUri(context, it) }.getOrNull() }
                val local = listOfNotNull(downloaded, ownedLocal, cache.read(model.cacheKey)).distinctBy { it.path }
                    .mapNotNull { file -> fileResolution(file)?.let { resolution -> file to resolution } }
                    .maxByOrNull { it.second.pixels }
                var fallback = local?.let { it.first.inputStream().use(::readBounded) }
                var fallbackResolution = local?.second
                if (fallback == null) model.localUri?.let(::localImage)?.use { input ->
                    val bytes = readBounded(input)
                    bytesResolution(bytes)?.let { fallback = bytes; fallbackResolution = it }
                }
                if (model.networkToken != 0L && (fallback == null || fallbackResolution?.needsUpgrade == true)) {
                    val candidates = StreamingArtworkUrls.candidates(model.remoteUrl)
                    var failure: Exception = IOException("Artwork is unavailable")
                    // A working local cover limits all upgrade attempts together to two seconds.
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(if (fallback != null) 2 else 8)
                    for ((index, url) in candidates.withIndex()) {
                        checkCancelled()
                        val remaining = deadline - System.nanoTime()
                        if (remaining <= 0L) break
                        try {
                            val request = client.newCall(Request.Builder().url(url).build())
                            request.timeout().timeout(remaining, TimeUnit.NANOSECONDS)
                            call = request
                            val bytes = request.execute().use { response ->
                                if (!response.isSuccessful) throw IOException("Artwork HTTP ${response.code}")
                                val body = response.body ?: throw IOException("Empty artwork")
                                if (body.contentLength() > StreamingArtworkCache.MAX_IMAGE_BYTES) throw IOException("Artwork is too large")
                                body.byteStream().use(::readBounded)
                            }
                            val dimensions = bytesResolution(bytes) ?: throw IOException("Invalid artwork dimensions")
                            val upgraded = index == 0 && candidates.size > 1
                            if (upgraded && dimensions.width < 256 || !dimensions.improves(fallbackResolution)) {
                                throw IOException("Invalid artwork dimensions")
                            }
                            checkCancelled()
                            // Cache publication failures must not prevent showing a successfully loaded cover.
                            runCatching { cache.write(model.cacheKey, bytes) }
                            stream = ByteArrayInputStream(bytes)
                            source = DataSource.REMOTE
                            break
                        } catch (problem: Exception) { failure = problem }
                        finally { call = null }
                    }
                    if (stream == null && fallback == null) throw failure
                }
                if (stream == null) stream = fallback?.let(::ByteArrayInputStream)
                if (stream == null) throw IOException("Artwork is unavailable")
                if (!cancelled) callback.onDataReady(stream)
            } catch (problem: Exception) { if (!cancelled) callback.onLoadFailed(problem) }
        }

        private fun fileResolution(file: File): StreamingArtworkResolution? = runCatching {
            if (file.length() !in 1..StreamingArtworkCache.MAX_IMAGE_BYTES) return null
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, dimensions)
            StreamingArtworkResolution(dimensions.outWidth, dimensions.outHeight).takeIf { it.usable }
        }.getOrNull()

        private fun bytesResolution(bytes: ByteArray): StreamingArtworkResolution? {
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
            return StreamingArtworkResolution(dimensions.outWidth, dimensions.outHeight).takeIf { it.usable }
        }

        private fun localImage(value: String): InputStream? = runCatching {
            val uri = Uri.parse(value)
            // Public videos/audio contain media samples, so read embedded art before an image stream.
            if (uri.scheme == "content" && uri.authority == "media" &&
                (uri.path.orEmpty().contains("/video/media/") || uri.path.orEmpty().contains("/audio/media/"))) {
                val retriever = MediaMetadataRetriever()
                try { retriever.setDataSource(context, uri); retriever.embeddedPicture?.let(::ByteArrayInputStream) }
                finally { retriever.release() }
            } else context.contentResolver.openInputStream(uri)
        }.getOrNull()

        private fun readBounded(input: InputStream): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size().toLong() + count > StreamingArtworkCache.MAX_IMAGE_BYTES) throw IOException("Artwork is too large")
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }

        private fun checkCancelled() { if (cancelled) throw IOException("Artwork load cancelled") }
        override fun cleanup() { stream?.close(); stream = null; call = null }
        override fun cancel() { cancelled = true; call?.cancel() }
        override fun getDataClass(): Class<InputStream> = InputStream::class.java
        override fun getDataSource(): DataSource = source
    }
}
