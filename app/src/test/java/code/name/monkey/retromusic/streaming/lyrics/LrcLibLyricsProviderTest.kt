package code.name.monkey.retromusic.streaming.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class LrcLibLyricsProviderTest {
    private val identity = LyricsIdentity("Song & Title", "Artist", 200_000)
    private val json = """{"id":1,"trackName":"Song & Title","artistName":"Artist","duration":200,"instrumental":false,"plainLyrics":"First\nSecond"}"""

    @Test fun rateLimitCooldownHonorsRetryAfterWithoutResendingOrSendingCredentials() = runBlocking {
        val requests = AtomicInteger()
        val now = AtomicLong(1_000)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("lrclib.net", request.url.host)
            assertEquals("Song & Title", request.url.queryParameter("track_name"))
            assertEquals("200.0", request.url.queryParameter("duration"))
            assertTrue(request.header("User-Agent").orEmpty().startsWith("RetroYT/"))
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            val rateLimited = requests.incrementAndGet() == 1
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (rateLimited) 429 else 200).message("test")
                .header("Content-Type", if (rateLimited) "text/html" else "application/json")
                .header("Retry-After", "120").body((if (rateLimited) "not JSON" else json)
                    .toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider = LrcLibLyricsProvider(client, now::get)
        repeat(2) {
            try { provider.get(identity); fail("Expected rate limit") }
            catch (failure: StreamingLyricsException) { assertEquals(StreamingLyricsFailure.RATE_LIMIT, failure.failure) }
        }
        assertEquals(1, requests.get())
        now.addAndGet(120_000)
        assertEquals(1L, provider.get(identity)?.id)
        assertEquals(2, requests.get())
    }

    @Test fun cancellingLyricsCancelsTheActualHttpCall() = runBlocking {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).addInterceptor { chain ->
            entered.countDown()
            while (!chain.call().isCanceled()) Thread.sleep(5)
            cancelled.countDown()
            throw IOException("cancelled")
        }.build()
        val provider = LrcLibLyricsProvider(client)
        val job = launch(Dispatchers.IO) { provider.get(identity) }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue("HTTP call must be cancelled with its observer", cancelled.await(1, TimeUnit.SECONDS))
    }

    @Test fun titleFallbackOmitsTheArtistFilterButKeepsTheExactTrackQuery() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/api/search", request.url.encodedPath)
            assertEquals(identity.title, request.url.queryParameter("track_name"))
            assertNull(request.url.queryParameter("artist_name"))
            assertNull(request.url.queryParameter("duration"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("test").header("Content-Type", "application/json")
                .body("[$json]".toResponseBody("application/json".toMediaType())).build()
        }.build()
        assertEquals(1L, LrcLibLyricsProvider(client).searchTitle(identity).single().id)
    }

    @Test fun concurrentTrackRequestsAreSequentialAndThrottled() = runBlocking {
        val running = AtomicInteger()
        val maximum = AtomicInteger()
        val previousEnd = AtomicLong()
        val shortestGap = AtomicLong(Long.MAX_VALUE)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val started = System.nanoTime()
            val previous = previousEnd.get()
            if (previous > 0) shortestGap.updateAndGet { minOf(it, started - previous) }
            val current = running.incrementAndGet()
            maximum.updateAndGet { maxOf(it, current) }
            try {
                Thread.sleep(20)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                    .message("test").header("Content-Type", "application/json")
                    .body(json.toResponseBody("application/json".toMediaType())).build()
            } finally {
                running.decrementAndGet()
                previousEnd.set(System.nanoTime())
            }
        }.build()
        val provider = LrcLibLyricsProvider(client)
        val first = async(Dispatchers.IO) { provider.get(identity) }
        val second = async(Dispatchers.IO) { provider.get(identity.copy(title = "Next")) }
        val third = async(Dispatchers.IO) { provider.get(identity.copy(title = "Third")) }
        assertNotNull(first.await())
        assertNotNull(second.await())
        assertNotNull(third.await())
        assertEquals(1, maximum.get())
        assertTrue("Provider asks clients to leave 200–500 ms between requests",
            shortestGap.get() >= TimeUnit.MILLISECONDS.toNanos(200))
    }
}
