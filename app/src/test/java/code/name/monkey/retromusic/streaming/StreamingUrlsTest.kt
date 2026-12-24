package code.name.monkey.retromusic.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingUrlsTest {
    private val videoId = "dQw4w9WgXcQ"

    @Test
    fun `video identifiers require exactly eleven safe characters`() {
        assertTrue(StreamingUrls.isVideoId(videoId))
        assertTrue(StreamingUrls.isVideoId("ab_CD-ef012"))
        listOf("", "dQw4w9WgXc", "dQw4w9WgXcQ1", "dQw4w9WgXc!", "dQw4w9WgXc\n")
            .forEach { assertFalse(it, StreamingUrls.isVideoId(it)) }
    }

    @Test
    fun `stable watch URL round trips without a signed audio URL`() {
        val url = StreamingUrls.watchUrl(videoId)
        assertEquals("https://www.youtube.com/watch?v=$videoId", url)
        assertEquals(videoId, StreamingUrls.idFromWatchUrl(url))
        assertFalse(StreamingUrls.isAudioUrl(url))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `watch URL rejects injected query parameters`() {
        StreamingUrls.watchUrl("$videoId&list=private")
    }

    @Test
    fun `watch URL parsing tolerates ordinary tracking but rejects ambiguous identifiers`() {
        assertEquals(
            videoId,
            StreamingUrls.idFromWatchUrl("https://www.youtube.com/watch?list=mix&v=$videoId&t=12")
        )
        listOf(
            "https://www.youtube.com/watch?v=$videoId&v=$videoId",
            "https://www.youtube.com/watch?v=$videoId&v=",
            "https://www.youtube.com/watch?video=$videoId",
            "https://www.youtube.com/watch?v=dQw4w9WgXc%51",
            "https://www.youtube.com/watch?v="
        ).forEach { assertNull(it, StreamingUrls.idFromWatchUrl(it)) }
    }

    @Test
    fun `watch URL parsing rejects different hosts schemes and resource paths`() {
        listOf(
            "http://www.youtube.com/watch?v=$videoId",
            "https://www.youtube.com.evil.example/watch?v=$videoId",
            "https://www.youtube.com@evil.example/watch?v=$videoId",
            "https://youtu.be/$videoId",
            "https://www.youtube.com/embed/$videoId",
            "https://www.youtube.com/watch/extra?v=$videoId",
            "https://www.youtube.com/watch%3Fv=$videoId",
            "file:///watch?v=$videoId",
            "not a URL"
        ).forEach { assertNull(it, StreamingUrls.idFromWatchUrl(it)) }
    }

    @Test
    fun `audio URLs allow only HTTPS Google video hosts`() {
        assertTrue(StreamingUrls.isAudioUrl("https://googlevideo.com/videoplayback?expire=42"))
        assertTrue(StreamingUrls.isAudioUrl("https://rr1---sn-test.googlevideo.com/videoplayback"))
        listOf(
            "http://rr1.googlevideo.com/videoplayback",
            "https://googlevideo.com.evil.example/videoplayback",
            "https://notgooglevideo.com/videoplayback",
            "https://googlevideo.com@evil.example/videoplayback",
            "https://user:password@rr1.googlevideo.com/videoplayback",
            "https://www.youtube.com/watch?v=$videoId",
            "https:///videoplayback",
            "//rr1.googlevideo.com/videoplayback",
            "data:audio/mpeg;base64,AAAA"
        ).forEach { assertFalse(it, StreamingUrls.isAudioUrl(it)) }
    }

    @Test
    fun `artwork URLs reject credentials malformed hosts and nonnetwork schemes`() {
        assertTrue(StreamingUrls.isHttps("https://i.ytimg.com/vi/$videoId/hqdefault.jpg"))
        listOf(
            "http://i.ytimg.com/art.jpg",
            "https://user@i.ytimg.com/art.jpg",
            "https:///art.jpg",
            "https://i.ytimg.com/art\n.jpg",
            "file:///sdcard/art.jpg",
            "content://media/external/images/1",
            ""
        ).forEach { assertFalse(it, StreamingUrls.isHttps(it)) }
    }

    @Test
    fun `unknown or negative catalogue durations become zero`() {
        assertEquals(0L, StreamingUrls.durationMillis(0L))
        assertEquals(0L, StreamingUrls.durationMillis(-1L))
        assertEquals(0L, StreamingUrls.durationMillis(Long.MIN_VALUE))
        assertEquals(185_000L, StreamingUrls.durationMillis(185L))
    }

    @Test
    fun `millisecond conversion saturates rather than overflowing`() {
        val largestExactSeconds = Long.MAX_VALUE / 1000L
        assertEquals(largestExactSeconds * 1000L, StreamingUrls.durationMillis(largestExactSeconds))
        assertEquals(Long.MAX_VALUE, StreamingUrls.durationMillis(largestExactSeconds + 1L))
        assertEquals(Long.MAX_VALUE, StreamingUrls.durationMillis(Long.MAX_VALUE))
    }
}
