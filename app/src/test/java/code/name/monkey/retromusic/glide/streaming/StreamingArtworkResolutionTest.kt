package code.name.monkey.retromusic.glide.streaming

import org.junit.Assert.*
import org.junit.Test

class StreamingArtworkResolutionTest {
    @Test fun smallOwnedArtMustNotOverrideABetterPersistedCover() {
        val owned = StreamingArtworkResolution(120, 120)
        val cached = StreamingArtworkResolution(1024, 1024)
        assertTrue(owned.needsUpgrade)
        assertTrue(cached.improves(owned))
        assertFalse(owned.improves(cached))
        assertFalse(cached.needsUpgrade)
    }

    @Test fun upgradesComparePhysicalPixelsWithoutFavoringDownloadOrCdnOrigin() {
        val videoCover = StreamingArtworkResolution(640, 360)
        assertFalse(videoCover.needsUpgrade)
        assertTrue(videoCover.improves(StreamingArtworkResolution(120, 120)))
        assertFalse(StreamingArtworkResolution(480, 360).improves(videoCover))
        assertFalse(videoCover.improves(videoCover))
    }

    @Test fun errorIconsInvalidImagesAndDecompressionBombsCannotReplaceWorkingArt() {
        val working = StreamingArtworkResolution(120, 120)
        listOf(StreamingArtworkResolution(-1, -1), StreamingArtworkResolution(16, 16),
            StreamingArtworkResolution(10_000, 10_000), StreamingArtworkResolution(Int.MAX_VALUE, Int.MAX_VALUE))
            .forEach { assertFalse(it.improves(working)); assertFalse(it.usable) }
    }

    @Test fun reconnectingCannotReuseAnOfflineLowResolutionGlideResult() {
        val offline = StreamingArtwork("track:abcdefghijk", "https://lh3.googleusercontent.com/art=w120-h120", networkToken = 0)
        val online = offline.copy(networkToken = 42)
        assertNotEquals(offline, online)
        assertNotEquals(offline.requestKey, online.requestKey)
        assertEquals(offline.cacheKey, online.cacheKey)
        assertEquals(online, online.copy())
    }
}
