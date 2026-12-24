package code.name.monkey.retromusic.metadata

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Dedicated metadata client: never installs a request/body logger or forwards credentials. */
class MetadataHttp(
    private val calls: Call.Factory = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build(),
    private val userAgent: String
) {
    @Volatile private var musicBrainzRetryAt = 0L
    @Volatile private var lastFmRetryAt = 0L

    suspend fun json(url: HttpUrl): JsonObject? = response(url)?.json

    internal suspend fun response(url: HttpUrl): MetadataResponse? {
        if (url.scheme != "https" || url.host !in HOSTS) return null
        val retryAt = if (url.host == "musicbrainz.org") musicBrainzRetryAt else lastFmRetryAt
        if (System.currentTimeMillis() < retryAt) return null
        val call = calls.newCall(Request.Builder().url(url).header("Accept", "application/json")
            .header("User-Agent", userAgent).build())
        return suspendCancellableCoroutine { pending ->
            pending.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (pending.isActive) pending.resume(null)
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            if (it.code == 429 || it.code == 503) {
                                val wait = it.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 3600) ?: 60
                                val next = System.currentTimeMillis() + wait * 1000
                                if (url.host == "musicbrainz.org") musicBrainzRetryAt = next else lastFmRetryAt = next
                            }
                            val body = it.body
                            if (!it.isSuccessful || body.contentLength() > MAX_BYTES) null else {
                                val source = body.source()
                                source.request(MAX_BYTES + 1)
                                if (source.buffer.size > MAX_BYTES) null else {
                                    val json = JsonParser.parseString(source.readUtf8())
                                    val objectValue = if (json.isJsonObject) json.asJsonObject else null
                                    val accepted = objectValue?.takeUnless { objectValue ->
                                        if (objectValue.get("error")?.asString == "29") {
                                            lastFmRetryAt = System.currentTimeMillis() + 60_000
                                        }
                                        objectValue.has("error")
                                    }
                                    accepted?.let { jsonValue ->
                                        val policy = it.cacheControl
                                        val cacheable = !policy.noStore && !policy.noCache && policy.maxAgeSeconds != 0
                                        MetadataResponse(jsonValue, cacheable, policy.maxAgeSeconds.takeIf { age -> age >= 0 }?.times(1000L),
                                            allowStale = policy.maxAgeSeconds < 0 && !policy.mustRevalidate)
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) { null }
                    if (pending.isActive) pending.resume(result)
                }
            })
        }
    }

    private companion object {
        const val MAX_BYTES = 1024L * 1024
        val HOSTS = setOf("musicbrainz.org", "ws.audioscrobbler.com")
    }
}

internal data class MetadataResponse(val json: JsonObject, val cacheable: Boolean, val maxAgeMs: Long?, val allowStale: Boolean)
