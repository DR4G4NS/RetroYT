package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.Image

class StreamingProviderThumbnailsTest {
    @Test fun areaOutranksTallNarrowThumbnailAndKeepsOriginalProviderUrl() {
        val small = image("https://lh3.googleusercontent.com/music=w120-h120", 120, 120)
        val tall = image("https://example.com/tall.jpg", 50, 1000)
        val large = image("https://i.ytimg.com/vi/00000000001/hq720.jpg", 1280, 720)
        assertEquals(large.url, streamingProviderThumbnail(listOf(small, tall, large)))
    }

    @Test fun invalidThumbnailUrlsNeverBecomeArtworkCandidates() {
        assertNull(streamingProviderThumbnail(listOf(image("http://example.com/cover.jpg", 1920, 1080))))
        assertNull(streamingProviderThumbnail(emptyList()))
    }

    private fun image(url: String, width: Int, height: Int) =
        Image(url, height, width, Image.ResolutionLevel.UNKNOWN)
}
