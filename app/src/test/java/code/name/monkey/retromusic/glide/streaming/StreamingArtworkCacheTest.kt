package code.name.monkey.retromusic.glide.streaming

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StreamingArtworkCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun offlineCacheSurvivesRestartAndThumbnailUrlChanges() {
        val directory = temporary.newFolder()
        val original = StreamingArtwork("track:abcdefghijk", "https://lh3.googleusercontent.com/art=w120-h120")
        val renewed = StreamingArtwork("track:abcdefghijk", "https://lh3.googleusercontent.com/renewed=w1024-h1024")
        assertEquals(original.cacheKey, renewed.cacheKey)
        val bytes = byteArrayOf(1, 2, 3, 4)
        StreamingArtworkCache(directory).write(original.cacheKey, bytes)
        assertArrayEquals(bytes, StreamingArtworkCache(directory).read(renewed.cacheKey)!!.readBytes())
        assertNull(StreamingArtworkCache(directory).read(StreamingArtwork("track:otherTrack1", original.remoteUrl).cacheKey))
    }

    @Test fun boundedLruEvictionKeepsTheRecentlyViewedCoverAndOwnedDownloadsOutsideTheCache() {
        val directory = temporary.newFolder()
        val cache = StreamingArtworkCache(directory, maxBytes = 8, maxEntries = 2)
        val owned = File(temporary.root, "download-cover.jpg").apply { writeBytes(byteArrayOf(9, 9)) }
        val first = cache.write("first", byteArrayOf(1, 1, 1, 1)).apply { setLastModified(1) }
        val second = cache.write("second", byteArrayOf(2, 2, 2, 2)).apply { setLastModified(2) }
        cache.read("first")
        cache.write("third", byteArrayOf(3, 3, 3, 3))
        assertTrue(first.isFile)
        assertFalse(second.exists())
        assertNotNull(cache.read("third"))
        assertArrayEquals(byteArrayOf(9, 9), owned.readBytes())
    }

    @Test fun invalidPublicationCannotEraseAnAlreadyCachedCover() {
        val cache = StreamingArtworkCache(temporary.newFolder())
        val original = byteArrayOf(1, 2, 3)
        cache.write("recording", original)
        assertThrows(IllegalArgumentException::class.java) { cache.write("recording", ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) {
            cache.write("recording", ByteArray(StreamingArtworkCache.MAX_IMAGE_BYTES.toInt() + 1))
        }
        assertArrayEquals(original, cache.read("recording")!!.readBytes())
    }

    @Test fun interruptedAtomicReplacementRestoresItsBackupWithoutNetwork() {
        val directory = temporary.newFolder()
        val cache = StreamingArtworkCache(directory)
        val file = cache.write("recording", byteArrayOf(4, 5, 6))
        assertTrue(file.renameTo(File(file.path + ".backup")))
        assertArrayEquals(byteArrayOf(4, 5, 6), StreamingArtworkCache(directory).read("recording")!!.readBytes())
    }

    @Test fun theIdentityCannotEscapeTheArtworkDirectory() {
        val directory = temporary.newFolder()
        val cache = StreamingArtworkCache(directory)
        val result = cache.write("../../external/path\u0000?", byteArrayOf(1))
        assertEquals(directory.canonicalFile, result.canonicalFile.parentFile)
        assertTrue(result.name.matches(Regex("[a-f0-9]{64}\\.image")))
    }
}
