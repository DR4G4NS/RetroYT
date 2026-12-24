package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingAlbumRepositoryTest {
    private val album = StreamingAlbum("OLAK5uy_native_album", "Native album", "Artist", null)

    @Test fun `album discovery uses native album extraction and rejects invalid catalogue entries`() = runBlocking {
        var requested = ""
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> = error("Albums must not search song videos")
            override fun resolve(videoId: String): ResolvedStreamingAudio = error("Not used")
            override fun searchAlbums(query: String): List<StreamingAlbum> {
                requested = query
                return listOf(album, album, album.copy(id = "../../bad"))
            }
        }
        val repository = NewPipeStreamingRepository(extractor, now = { 0L })
        assertEquals(listOf(album), repository.searchAlbums("  Artist  "))
        assertEquals("Artist", requested)
    }

    @Test fun `native album repository preserves order and repeated track occurrences`() = runBlocking {
        val opening = StreamingTrack("zyxwvutsrqp", "Opening", "Artist", 180_000, null)
        val closing = opening.copy(id = "abcdefghijk", title = "Closing")
        val ordered = listOf(opening, closing, opening)
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = emptyList<StreamingTrack>()
            override fun resolve(videoId: String): ResolvedStreamingAudio = error("Not used")
            override fun albumTracks(album: StreamingAlbum) = StreamingAlbumTracks(ordered)
        }
        val result = NewPipeStreamingRepository(extractor, now = { 0L }).albumTracks(album)
        assertEquals(ordered, result.tracks)
        assertTrue(!result.truncated)
    }
}
