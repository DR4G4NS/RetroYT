package code.name.monkey.retromusic.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class StreamingHomeRecommendationsTest {
    private fun track(id: String, artist: String = "Artist", title: String = id, duration: Long = 180_000) =
        StreamingTrack(id, title, artist, duration, null)

    @Test fun `quick picks interleave history favorites and fresh music without duplicates`() {
        val recent = track("recent")
        val favorite = track("favorite")
        val discovery = track("discovery")
        val library = StreamingLibrarySnapshot(favorites = listOf(recent, favorite),
            recentlyPlayed = listOf(StreamingHistoryEntry(recent, 200)))
        val shelves = StreamingHomeRecommendations.from(library, listOf(discovery, recent))
        assertEquals(listOf("recent", "discovery", "favorite"), shelves.quickPicks.map { it.id })
    }

    @Test fun `forgotten favorites exclude recent listening and place never played songs first`() {
        val day = 24 * 60 * 60_000L
        val now = 30 * day
        val never = track("never")
        val forgotten = track("old")
        val recent = track("recent")
        val library = StreamingLibrarySnapshot(favorites = listOf(recent, forgotten, never), recentlyPlayed = listOf(
            StreamingHistoryEntry(recent, now - day), StreamingHistoryEntry(forgotten, now - 20 * day)))
        val shelves = StreamingHomeRecommendations.from(library, emptyList(), now)
        assertEquals(listOf(never, forgotten), shelves.forgottenFavorites)
    }

    @Test fun `refresh rotates real artist seeds and removes topic channel suffix`() {
        val library = StreamingLibrarySnapshot(favorites = listOf(track("a", "First - Topic"), track("b", "Second")))
        val first = StreamingHomeQueries.from(library, "music", 0)
        val second = StreamingHomeQueries.from(library, "music", 1)
        assertEquals("First music", first.discovery)
        assertEquals("Second music video", second.videos)
        assertEquals("Second", second.albums)
        assertEquals(listOf("Second", "First"), second.albumArtists)
        assertTrue(first.personalized)
    }

    @Test fun `album recommendation rejects a matching title by an unrelated artist`() = runBlocking {
        val unrelated = StreamingAlbum("OLAK5uy_unrelated", "The Magic of Enya", "Róisín", null)
        val own = StreamingAlbum("OLAK5uy_magic_album", "Primary Colours", "MAGIC!", null)
        val albums = streamingRecommendedAlbums(listOf("MAGIC!"), "music") { listOf(unrelated, own) }
        assertEquals(listOf(own), albums)
    }

    @Test fun `an unmatched uploader seed advances to another actual listening artist`() = runBlocking {
        val queries = mutableListOf<String>()
        val album = StreamingAlbum("OLAK5uy_romance_album", "Romance", "Luis Miguel", null)
        val albums = streamingRecommendedAlbums(listOf("MusicGod", "Luis Miguel", "MAGIC!"), "music") { artist ->
            queries += artist
            if (artist == "MusicGod") listOf(album.copy(artist = "Confetti", title = "MusicGod")) else listOf(album)
        }
        assertEquals(listOf("MusicGod", "Luis Miguel"), queries)
        assertEquals(listOf(album), albums)
    }

    @Test fun `artist identity accepts channel suffixes accents and punctuation without title matching`() {
        assertEquals(streamingArtistIdentity("MAGIC!"), streamingArtistIdentity("MagicVEVO"))
        assertEquals(streamingArtistIdentity("Luis Miguel"), streamingArtistIdentity("LUIS MIGUEL - Topic"))
        assertEquals(streamingArtistIdentity("Róisín"), streamingArtistIdentity("Roisin Oficial"))
        assertFalse(streamingArtistIdentity("MAGIC!") == streamingArtistIdentity("Sauce Five"))
    }

    @Test fun `video shelf ranks official videos without hiding unlabeled uploads or lyrics`() {
        val video = track("video", title = "Artist - Song (Official Music Video)")
        val upload = track("upload", title = "My favorite song")
        val lyrics = track("lyrics", title = "Artist - Song (Lyric Video)")
        val audio = track("audio", title = "Artist - Song (Official Audio)")
        assertEquals(listOf(video, upload, lyrics, audio), streamingMusicVideos(listOf(lyrics, audio, upload, video, upload)))
        assertFalse(StreamingHomeQueries.from(StreamingLibrarySnapshot(), "music", 0).personalized)
    }

    @Test fun `quick picks look beyond a dominant artist and separate channel aliases`() {
        val history = (0 until 20).map { StreamingHistoryEntry(track("recent$it", "First - Topic"), 100L - it) }
        val second = track("second", "Second")
        val third = track("third", "Third")
        val shelves = StreamingHomeRecommendations.from(StreamingLibrarySnapshot(recentlyPlayed = history,
            favorites = listOf(track("alias", "FirstVEVO"), second)), listOf(third))
        assertEquals(listOf("First - Topic", "Third", "Second"), shelves.quickPicks.take(3).map { it.artist })
        assertEquals(12, shelves.quickPicks.size)
        assertEquals(12, shelves.quickPicks.map { it.id }.distinct().size)
    }

    @Test fun `home discovery uses up to three distinct artist seeds and refresh rotates them`() {
        val library = StreamingLibrarySnapshot(favorites = listOf(
            track("a", "First"), track("b", "First - Topic"), track("c", "Second"),
            track("d", "Third"), track("e", "Fourth")))
        assertEquals(listOf("First music", "Second music", "Third music"),
            StreamingHomeQueries.from(library, "music", 0).discoveryQueries)
        assertEquals(listOf("Second music", "Third music", "Fourth music"),
            StreamingHomeQueries.from(library, "music", 1).discoveryQueries)
    }

    @Test fun `discovery pages interleave without dropping songs after duplicate entries`() {
        val first = track("first")
        val second = track("second")
        val third = track("third")
        assertEquals(listOf(first, second, third), streamingInterleaveDiscoveries(listOf(
            listOf(first, third), listOf(second, first)), 3))
        assertTrue(streamingInterleaveDiscoveries(listOf(listOf(first)), 0).isEmpty())
    }

    @Test fun `latest listen wins when imported history contains an older duplicate`() {
        val day = 24 * 60 * 60_000L
        val favorite = track("favorite")
        val shelves = StreamingHomeRecommendations.from(StreamingLibrarySnapshot(favorites = listOf(favorite),
            recentlyPlayed = listOf(StreamingHistoryEntry(favorite, 29 * day),
                StreamingHistoryEntry(favorite, day))), emptyList(), 30 * day)
        assertTrue(shelves.forgottenFavorites.isEmpty())
    }

    @Test fun `radio seeds follow actual recency and include different artists`() {
        val old = track("00000000001", "First")
        val newest = track("00000000002", "First - Topic")
        val favorite = track("00000000003", "Second")
        val library = StreamingLibrarySnapshot(favorites = listOf(favorite), recentlyPlayed = listOf(
            StreamingHistoryEntry(old, 10), StreamingHistoryEntry(newest, 20)))
        assertEquals(listOf(newest.id, favorite.id), StreamingHomeQueries.from(library, "music", 0).radioSeeds)
        assertEquals(listOf(old.id, favorite.id), StreamingHomeQueries.from(library, "music", 1).radioSeeds)
    }

    @Test fun `account ranking stays ahead of public discovery including familiar recommendations`() {
        val recent = track("recent")
        val personal = track("personal")
        val radio = track("radio")
        val catalogue = track("catalogue")
        val result = streamingHomeDiscoveryMix(listOf(recent, personal), listOf(radio, personal),
            listOf(catalogue, radio), setOf(recent.id))
        assertEquals(listOf(recent, personal, radio, catalogue), result)
    }

    @Test fun `discovery rejects obvious nonmusic and keeps familiar music as a fallback`() {
        val music = track("music")
        val tutorial = track("tutorial", title = "Piano tutorial for beginners")
        assertEquals(listOf(music), streamingHomeDiscoveryMix(listOf(tutorial, music), emptyList(),
            emptyList(), setOf(music.id)))
    }

    @Test fun `quick picks prefer recently liked songs over incidental listening`() {
        val incidental = track("incidental", title = "An incidental song")
        val favorite = track("favorite", title = "A liked song")
        val library = StreamingLibrarySnapshot(favorites = listOf(favorite), recentlyPlayed = listOf(
            StreamingHistoryEntry(incidental, 20), StreamingHistoryEntry(favorite, 10)))
        assertEquals(favorite, StreamingHomeRecommendations.from(library, emptyList()).quickPicks.first())
    }

    @Test fun `quick picks do not fill radio shortcuts with duplicates of the same recording`() {
        val song = track("original", "TheFatRat", "Windfall")
        val lyrics = track("lyrics", "Lyrics channel", "TheFatRat - Windfall (Lyrics)")
        val next = track("next", "TheFatRat", "Monody")
        val library = StreamingLibrarySnapshot(recentlyPlayed = listOf(StreamingHistoryEntry(song, 20)))
        assertEquals(listOf(song, next), StreamingHomeRecommendations.from(library, listOf(lyrics, next)).quickPicks)
    }

    @Test fun `cold start has one localized independent music fallback`() {
        val empty = StreamingLibrarySnapshot()
        assertEquals("éxitos del momento", StreamingHomeQueries.from(empty, "canciones populares", 0, "es")
            .fallbackDiscoveryQuery)
        assertEquals("popular songs", StreamingHomeQueries.from(empty, "popular music", 0, "en")
            .fallbackDiscoveryQuery)
        assertEquals(null, StreamingHomeQueries.from(empty, "popular songs", 0, "en").fallbackDiscoveryQuery)
        val personal = empty.copy(favorites = listOf(track("favorite", "My artist")))
        assertEquals(null, StreamingHomeQueries.from(personal, "music", 0, "es").fallbackDiscoveryQuery)
    }
}
