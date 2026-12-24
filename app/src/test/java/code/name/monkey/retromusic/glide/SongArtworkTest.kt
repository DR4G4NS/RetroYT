package code.name.monkey.retromusic.glide

import code.name.monkey.retromusic.glide.audiocover.AudioFileCover
import code.name.monkey.retromusic.model.Song
import com.bumptech.glide.signature.ObjectKey
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class SongArtworkTest {
    @Test fun tracksWithTheSameAlbumAndTimestampKeepTheirOwnCoverSources() {
        val first = RetroGlideExtension.getSongModel(song(1, "/music/first.mp3"), false)
        val second = RetroGlideExtension.getSongModel(song(2, "/music/second.mp3"), false)

        assertEquals("/music/first.mp3", first.filePath)
        assertEquals("/music/second.mp3", second.filePath)
        assertEquals(42L, first.fallbackAlbumId)
        assertEquals(42L, second.fallbackAlbumId)
        assertNotEquals(first, second)
        assertFalse(cacheKey(first).contentEquals(cacheKey(second)))
    }

    @Test fun ignoringMediaStoreCannotReuseAnAlbumFallbackFromTheCache() {
        val track = song(1, "/music/first.mp3")
        val withFallback = RetroGlideExtension.getSongModel(track, false)
        val fileOnly = RetroGlideExtension.getSongModel(track, true)

        assertNull(fileOnly.fallbackAlbumId)
        assertNotEquals(withFallback, fileOnly)
        assertFalse(cacheKey(withFallback).contentEquals(cacheKey(fileOnly)))
    }

    private fun cacheKey(cover: AudioFileCover): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        ObjectKey(cover).updateDiskCacheKey(digest)
        return digest.digest()
    }

    private fun song(id: Long, path: String) = Song(
        id = id,
        title = "Track $id",
        trackNumber = 0,
        year = 0,
        duration = 1000,
        data = path,
        dateModified = 123,
        albumId = 42,
        albumName = "Unknown",
        artistId = 7,
        artistName = "Artist",
        composer = null,
        albumArtist = null
    )
}
