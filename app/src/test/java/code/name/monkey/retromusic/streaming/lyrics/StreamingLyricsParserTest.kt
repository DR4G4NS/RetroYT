package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.streaming.StreamingTrack
import org.junit.Assert.*
import org.junit.Test

class StreamingLyricsParserTest {
    private val track = StreamingTrack("dQw4w9WgXcQ", "Eyes Closed", "Imagine Dragons", 200_000, null)
    private fun record(title: String = track.title, artist: String = track.artist, duration: Double = 200.0,
                       plain: String? = "First verse\nSecond verse", synced: String? = "[00:10.00]First verse\n[00:20.50]Second verse") =
        LrcLibRecord(1, title, artist, duration, false, plain, synced)

    @Test fun youtubeDecorationsAreRemovedWithoutChangingTheSongVersion() {
        val identity = StreamingLyricsMetadata.identities(track.copy(
            title = "Imagine Dragons - Eyes Closed (Official Music Video) [4K]", artist = "ImagineDragonsVEVO"
        )).single()
        assertEquals("Eyes Closed", identity.title)
        assertEquals("ImagineDragons", identity.artist)
        assertTrue(StreamingLyricsMetadata.matches(identity, record()))
        assertEquals("La Incondicional", StreamingLyricsMetadata.identities(track.copy(
            title = "Luis Miguel - La Incondicional (Video Oficial)", artist = "Luis Miguel - Topic"
        )).single().title)
    }

    @Test fun liveRemixAcousticAndCoverVersionsNeverMatchAlbumLyrics() {
        for (version in listOf("Live", "Remix", "Acoustic", "Cover", "Sped Up", "Slowed")) {
            val identity = StreamingLyricsMetadata.identities(track.copy(title = "Eyes Closed ($version)")).single()
            assertNull(version, StreamingLyricsMatcher.select(identity, listOf(record())))
        }
    }

    @Test fun anUnrelatedArtistOrSimilarTitleIsRejected() {
        val identity = StreamingLyricsMetadata.identities(track).single()
        assertNull(StreamingLyricsMatcher.select(identity, listOf(record(artist = "Other Artist"))))
        assertNull(StreamingLyricsMatcher.select(identity, listOf(record(title = "Eyes Wide Closed"))))
        assertNull(StreamingLyricsMatcher.select(identity, listOf(record(duration = 260.0))))
    }

    @Test fun titlePrefixCanRecoverAnArtistFromAnUploaderName() {
        val identities = StreamingLyricsMetadata.identities(track.copy(
            title = "Imagine Dragons - Eyes Closed (Lyrics)", artist = "Lyrics Channel"
        ))
        assertEquals(2, identities.size)
        assertNull(StreamingLyricsMatcher.select(identities.first(), listOf(record())))
        assertEquals(StreamingLyricsKind.SYNCED, StreamingLyricsMatcher.select(identities.last(), listOf(record()))?.kind)
    }

    @Test fun unicodeSeparatorsAndSpanishLyricsLabelsPreserveTheRealIdentity() {
        val identity = StreamingLyricsMetadata.identities(track.copy(
            title = "Imagine Dragons — Eyes Closed [Letra/Lyrics] | Official Lyric Video",
            artist = "Imagine\u00a0Dragons — Topic"
        )).single()
        assertEquals("Eyes Closed", identity.title)
        assertEquals("Imagine Dragons", identity.artist)
        assertEquals(StreamingLyricsKind.SYNCED, StreamingLyricsMatcher.select(identity, listOf(record()))?.kind)
    }

    @Test fun featuringCreditsCanMatchProviderMetadataWithoutAcceptingAnotherGuest() {
        val identity = StreamingLyricsMetadata.identities(track.copy(
            title = "Eyes Closed (feat. Guest)", artist = "Imagine Dragons ft. Guest"
        )).single()
        assertEquals("Eyes Closed", identity.title)
        assertEquals("Imagine Dragons", identity.artist)
        assertEquals(StreamingLyricsKind.SYNCED, StreamingLyricsMatcher.select(identity,
            listOf(record(artist = "Imagine Dragons feat. Guest")))?.kind)
        assertNull(StreamingLyricsMatcher.select(identity,
            listOf(record(artist = "Imagine Dragons feat. Another Guest"))))
        val prefixed = StreamingLyricsMetadata.identities(track.copy(
            title = "Imagine Dragons ft. Guest — Eyes Closed | Lyrics | Official Video", artist = "Uploader"
        )).last()
        assertEquals("Eyes Closed", prefixed.title)
        assertEquals("Imagine Dragons", prefixed.artist)
        assertTrue(StreamingLyricsMetadata.matches(prefixed, record(artist = "Imagine Dragons feat. Guest")))
    }

    @Test fun aMusicVideoWithAnIntroCanUsePlainLyricsWithoutInventingSynchronization() {
        val identity = StreamingLyricsMetadata.identities(track.copy(durationMs = 245_000)).single()
        assertEquals(StreamingLyricsKind.PLAIN, StreamingLyricsMatcher.select(identity, listOf(record()))?.kind)
        assertNull(StreamingLyricsMatcher.select(identity.copy(durationMs = 400_000), listOf(record())))
    }

    @Test fun synchronizedLyricsRequireCompatibleKnownDuration() {
        val identity = StreamingLyricsMetadata.identities(track).single()
        assertEquals(StreamingLyricsKind.SYNCED, StreamingLyricsMatcher.select(identity, listOf(record(duration = 202.0)))?.kind)
        assertEquals(StreamingLyricsKind.PLAIN, StreamingLyricsMatcher.select(identity, listOf(record(duration = 202.1)))?.kind)
        assertEquals(StreamingLyricsKind.PLAIN, StreamingLyricsMatcher.select(identity.copy(durationMs = 0), listOf(record()))?.kind)
    }

    @Test fun aCloserPlainRecordDoesNotHideValidSynchronizedLyrics() {
        val identity = StreamingLyricsMetadata.identities(track).single()
        val result = StreamingLyricsMatcher.select(identity, listOf(record(synced = null), record(duration = 201.0)))
        assertEquals(StreamingLyricsKind.SYNCED, result?.kind)
    }

    @Test fun instrumentalAndUnusableTimedTextHaveDistinctResults() {
        val identity = StreamingLyricsMetadata.identities(track).single()
        assertEquals(StreamingLyricsKind.INSTRUMENTAL, StreamingLyricsMatcher.select(identity,
            listOf(record().copy(instrumental = true, plainLyrics = null, syncedLyrics = null)))?.kind)
        assertEquals(StreamingLyricsKind.PLAIN, StreamingLyricsMatcher.select(identity,
            listOf(record(synced = "No timestamps here")))?.kind)
        assertNull(StreamingLyricsMatcher.select(identity, listOf(record(plain = null, synced = "No timestamps here"))))
    }

    @Test fun repeatedTimestampsOffsetsAndFractionsKeepActualProviderTiming() {
        val lines = StreamingLrcParser.parse("[offset:-250]\n[00:10.5][01:10.500]First\n[00:20]Second\n[00:30.25]Third", 100_000)
        assertEquals(listOf(10_250L, 19_750L, 30_000L, 70_250L), lines.map { it.timeMs })
        assertEquals(listOf("First", "Second", "Third", "First"), lines.map { it.text })
    }

    @Test fun enhancedWordTagsAndDuplicateTimesDoNotInventLineTimestamps() {
        val lines = StreamingLrcParser.parse("[00:10.00]<00:10.00>First <00:10.20>line\n[00:10.00]Translation\n[00:20.00]Second", 100_000)
        assertEquals(10_000L, lines.first().timeMs)
        assertEquals("First line\nTranslation", lines.first().text)
        assertEquals(2, lines.size)
    }

    @Test fun malformedOrOutOfRangeTimesCannotBecomeSynchronizedLyrics() {
        assertTrue(StreamingLrcParser.parse("plain text\nmore plain text", 100_000).isEmpty())
        assertTrue(StreamingLrcParser.parse("[00:99.00]invalid\n[999:00.00]outside", 100_000).isEmpty())
        assertTrue(StreamingLrcParser.parse("[00:10.00]Only one timed line", 100_000).isEmpty())
        assertTrue(StreamingLrcParser.parse("[00:10:00]Ambiguous time\n[00:20:00]Another", 100_000).isEmpty())
        assertTrue(StreamingLrcParser.parse("q".repeat(100_001), 100_000).isEmpty())
    }

    @Test fun aTimestampInsideTheLyricTextCannotCreateAnotherTimedLine() {
        val lines = StreamingLrcParser.parse("[00:10.00]Say [00:20.00] out loud\n[00:30.00]Second", 100_000)
        assertEquals(listOf(10_000L, 30_000L), lines.map { it.timeMs })
        assertEquals("Say [00:20.00] out loud", lines.first().text)
    }

    @Test fun selectingTheActiveLineHandlesIntroSeekAndRewind() {
        val lines = StreamingLrcParser.parse("[00:10.00]First\n[00:20.00]Second\n[00:30.00]Third", 100_000)
        assertEquals(-1, activeLyricLine(lines, 0))
        assertEquals(0, activeLyricLine(lines, 10_000))
        assertEquals(1, activeLyricLine(lines, 29_999))
        assertEquals(2, activeLyricLine(lines, 90_000))
        assertEquals(0, activeLyricLine(lines, 15_000))
        assertEquals(-1, activeLyricLine(emptyList(), 0))
    }
}
