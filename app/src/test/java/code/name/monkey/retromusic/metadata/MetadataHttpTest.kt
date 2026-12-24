package code.name.monkey.retromusic.metadata

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MetadataHttpTest {
    private fun response(request: Request, body: String, code: Int = 200) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .header("Retry-After", "60").body(body.toResponseBody("application/json".toMediaType())).build()

    @Test fun oversizedMalformedAndRedirectedResponsesAreRejected() = runBlocking {
        for ((body, code) in listOf("x".repeat(1024 * 1024 + 1) to 200, "[]" to 200, "broken" to 200, "{}" to 302)) {
            val client = OkHttpClient.Builder().addInterceptor { response(it.request(), body, code) }.build()
            assertNull(MetadataHttp(client, "RetroYT-test").json("https://musicbrainz.org/ws/2/artist".toHttpUrl()))
        }
    }

    @Test fun rateLimitPausesOnlyTheAffectedProvider() = runBlocking {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            response(it.request(), "{}", if (it.request().url.host == "musicbrainz.org") 429 else 200)
        }.build()
        val http = MetadataHttp(client, "RetroYT-test")
        val mb = "https://musicbrainz.org/ws/2/artist".toHttpUrl()
        assertNull(http.json(mb))
        assertNull(http.json(mb))
        assertNotNull(http.json("https://ws.audioscrobbler.com/2.0/".toHttpUrl()))
        assertEquals(2, requests.get())
    }

    @Test fun cancellationCancelsTheActualCall() = runBlocking {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).addInterceptor {
            entered.countDown()
            while (!it.call().isCanceled()) Thread.sleep(5)
            cancelled.countDown()
            throw IOException("cancelled")
        }.build()
        val job = launch(Dispatchers.IO) {
            MetadataHttp(client, "RetroYT-test").json("https://musicbrainz.org/ws/2/artist".toHttpUrl())
        }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue(cancelled.await(1, TimeUnit.SECONDS))
    }

    @Test fun untrustedHostsAndCleartextNeverReachTheClient() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("untrusted request") }.build()
        val http = MetadataHttp(client, "RetroYT-test")
        assertNull(http.json("https://example.com/".toHttpUrl()))
        assertNull(http.json("http://musicbrainz.org/".toHttpUrl()))
    }
}
