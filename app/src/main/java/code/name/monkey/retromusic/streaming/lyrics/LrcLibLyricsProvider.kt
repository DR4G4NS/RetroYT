package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.BuildConfig
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal interface StreamingLyricsProvider {
    suspend fun get(identity: LyricsIdentity): LrcLibRecord?
    suspend fun search(identity: LyricsIdentity): List<LrcLibRecord>
    suspend fun searchTitle(identity: LyricsIdentity): List<LrcLibRecord> = emptyList()
}

/** A separate anonymous client: account credentials and YouTube cookies never reach LRCLIB. */
internal class LrcLibLyricsProvider(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build(),
    private val now: () -> Long = System::currentTimeMillis
) : StreamingLyricsProvider {
    private val requestGate = Mutex()
    private var lastRequestFinishedAt = 0L
    private var retryAfter = 0L

    override suspend fun get(identity: LyricsIdentity): LrcLibRecord? {
        val body = request("get", identity) ?: return null
        return LrcLibLyricsCodec.decode(body).singleOrNull()
    }

    override suspend fun search(identity: LyricsIdentity): List<LrcLibRecord> =
        request("search", identity)?.let(LrcLibLyricsCodec::decode).orEmpty()

    override suspend fun searchTitle(identity: LyricsIdentity): List<LrcLibRecord> =
        request("search", identity, includeArtist = false)?.let(LrcLibLyricsCodec::decode).orEmpty()

    private suspend fun request(endpoint: String, identity: LyricsIdentity, includeArtist: Boolean = true): String? = requestGate.withLock {
        if (retryAfter > now()) throw StreamingLyricsException(StreamingLyricsFailure.RATE_LIMIT)
        val wait = 300L - (now() - lastRequestFinishedAt)
        if (wait > 0) delay(wait)
        val url = "https://lrclib.net/api/$endpoint".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", identity.title)
        if (includeArtist) url.addQueryParameter("artist_name", identity.artist)
        if (endpoint == "get" && identity.durationMs in 1_000..3_600_000) {
            url.addQueryParameter("duration", (identity.durationMs / 1_000.0).toString())
        }
        val request = Request.Builder().url(url.build())
            .header("Accept", "application/json")
            .header("User-Agent", "RetroYT/${BuildConfig.VERSION_NAME} (https://github.com/DR4G4NS/RetroYT)")
            .build()
        try {
            val response = execute(request)
            if (response.code == 429 || response.code == 503) {
                val timestamp = now()
                val wait = retryDelayMillis(response.retryAfter, timestamp)
                retryAfter = if (wait > Long.MAX_VALUE - timestamp) Long.MAX_VALUE else timestamp + wait
                throw StreamingLyricsException(if (response.code == 429) StreamingLyricsFailure.RATE_LIMIT else StreamingLyricsFailure.SERVICE)
            }
            if (response.code == 404) return@withLock null
            if (response.code !in 200..299 || !response.contentType.startsWith("application/json")) {
                throw StreamingLyricsException(StreamingLyricsFailure.SERVICE)
            }
            response.body
        } finally {
            lastRequestFinishedAt = now()
        }
    }

    private data class Body(val code: Int, val contentType: String, val retryAfter: String?, val body: String)

    private suspend fun execute(request: Request): Body = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val source = response.body?.source()
                        if (response.body?.contentLength()?.let { it > MAX_BYTES } == true ||
                            source?.request(MAX_BYTES + 1) == true
                        ) throw IOException("Lyrics response too large")
                        val result = Body(response.code, response.header("Content-Type").orEmpty(),
                            response.header("Retry-After"), source?.readString(Charsets.UTF_8).orEmpty())
                        if (continuation.isActive) continuation.resume(result)
                    }
                } catch (failure: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(
                        if (failure is IOException) failure else StreamingLyricsException(StreamingLyricsFailure.SERVICE, failure)
                    )
                }
            }
        })
    }

    internal companion object {
        private const val MAX_BYTES = 512L * 1024L

        fun retryDelayMillis(header: String?, now: Long): Long {
            header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let {
                return it.coerceAtMost(Long.MAX_VALUE / 1_000L) * 1_000L
            }
            val date = runCatching {
                SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = false
                }.parse(header.orEmpty())?.time
            }.getOrNull()
            return date?.let { (it - now).coerceAtLeast(0) } ?: 60_000L
        }
    }
}

internal object LrcLibLyricsCodec {
    fun decode(json: String): List<LrcLibRecord> {
        if (json.length > 512 * 1024) throw StreamingLyricsException(StreamingLyricsFailure.SERVICE)
        val root = try { JsonParser.parseString(json) } catch (failure: Exception) {
            throw StreamingLyricsException(StreamingLyricsFailure.SERVICE, failure)
        }
        val objects = when {
            root.isJsonObject -> listOf(root)
            root.isJsonArray -> root.asJsonArray.take(100)
            else -> throw StreamingLyricsException(StreamingLyricsFailure.SERVICE)
        }
        return objects.mapNotNull { element ->
            if (!element.isJsonObject) return@mapNotNull null
            val record = element.asJsonObject
            val id = record.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asString?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val title = record.string("trackName") ?: record.string("name") ?: return@mapNotNull null
            val artist = record.string("artistName") ?: return@mapNotNull null
            LrcLibRecord(id, title.take(200), artist.take(200), record.number("duration") ?: 0.0,
                record.get("instrumental")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false,
                record.string("plainLyrics")?.takeIf { it.length <= 100_000 },
                record.string("syncedLyrics")?.takeIf { it.length <= 100_000 })
        }
    }

    private fun JsonObject.string(name: String): String? = get(name)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.number(name: String): Double? = get(name)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.let { runCatching { it.asDouble }.getOrNull() }?.takeIf { it.isFinite() }
}
