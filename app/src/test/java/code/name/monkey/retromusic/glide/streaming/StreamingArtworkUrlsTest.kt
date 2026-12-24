package code.name.monkey.retromusic.glide.streaming

import org.junit.Assert.*
import org.junit.Test

class StreamingArtworkUrlsTest {
    @Test fun musicThumbnailsRequestReadableArtButKeepTheOriginalAsFallback() {
        val original = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        assertEquals(listOf("https://lh3.googleusercontent.com/abc=w1024-h1024-l90-rj", original),
            StreamingArtworkUrls.candidates(original))
        val square = "https://yt3.ggpht.com/abc=s120"
        assertEquals(listOf("https://yt3.ggpht.com/abc=s1024", square), StreamingArtworkUrls.candidates(square))
    }

    @Test fun alreadyLargerSourceImagesAreNotDowngradedOrFetchedTwice() {
        val original = "https://lh3.googleusercontent.com/abc=w1600-h1600-l90-rj"
        assertEquals(listOf(original), StreamingArtworkUrls.candidates(original))
    }

    @Test fun publicVideoThumbnailsUpgradeWithAnOriginalFallback() {
        val original = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"
        assertEquals(listOf("https://i.ytimg.com/vi/abcdefghijk/hq720.jpg", original),
            StreamingArtworkUrls.candidates(original))
        val largest = "https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg"
        assertEquals(listOf(largest), StreamingArtworkUrls.candidates(largest))
    }

    @Test fun signedAndUnrecognizedImageAddressesStayIntact() {
        val signed = "https://lh3.googleusercontent.com/abc=w120-h120?sig=s120"
        val other = "https://art.example.com/abc=w120-h120"
        assertEquals(listOf(signed), StreamingArtworkUrls.candidates(signed))
        assertEquals(listOf(other), StreamingArtworkUrls.candidates(other))
        val fake = "https://lh3.googleusercontent.com.evil.example/abc=w120-h120"
        assertEquals(listOf(fake), StreamingArtworkUrls.candidates(fake))
    }

    @Test fun credentialsPlainHttpAndInvalidUrisAreRejected() {
        listOf(null, "", "http://i.ytimg.com/a.jpg", "https://user:pass@i.ytimg.com/a.jpg", "https://i.ytimg.com:81/a.jpg",
            "https://not an address/a.jpg").forEach { assertTrue(StreamingArtworkUrls.candidates(it).isEmpty()) }
    }
}
