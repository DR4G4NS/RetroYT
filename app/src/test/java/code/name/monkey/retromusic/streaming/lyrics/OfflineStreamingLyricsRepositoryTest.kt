package code.name.monkey.retromusic.streaming.lyrics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineStreamingLyricsRepositoryTest {
    private val dispatcher = StandardTestDispatcher()
    private val lrc = "[ar:Vicente Fernández]\n[ti:Estos Celos]\n[00:22.72]Te miré\n[00:30.12]Tan bonita"

    @Test fun storedLrcPreservesAccentsAndItsOriginalTimeline() {
        val result = parseOfflineLyrics("\uFEFF$lrc", 190_000)
        assertEquals(StreamingLyricsKind.SYNCED, result.kind)
        assertEquals(listOf(22_720L, 30_120L), result.lines.map { it.timeMs })
        assertEquals("Te miré\nTan bonita", result.plainText)
    }

    @Test fun plainSidecarsDoNotDisplayLrcMetadata() {
        val result = parseOfflineLyrics("[ti:Song]\n[ar:Artist]\n[Chorus]\nEsta es la letra", 0)
        assertEquals(StreamingLyricsKind.PLAIN, result.kind)
        assertEquals("[Chorus]\nEsta es la letra", result.plainText)
        assertEquals(StreamingLyricsKind.UNAVAILABLE, parseOfflineLyrics("[ti:Song]", 0).kind)
        assertEquals(StreamingLyricsKind.UNAVAILABLE, parseOfflineLyrics(null, 0).kind)
    }

    @Test fun oversizedSidecarIsRejectedBeforeLoadingItIntoThePlayer() {
        assertNull("á".repeat(100_001).byteInputStream().use(::readOfflineLyrics))
        assertEquals("á".repeat(100_000), "á".repeat(100_000).byteInputStream().use(::readOfflineLyrics))
    }

    @Test fun successfulLocalLyricsAreCachedAndExplicitRetryRereadsTheSidecar() = runTest(dispatcher) {
        var reads = 0
        val repository = OfflineStreamingLyricsRepository({ reads++; lrc }, dispatcher)
        val uri = "content://media/external/video/media/42"
        repeat(3) { assertEquals(StreamingLyricsKind.SYNCED, repository.lyrics(uri, 190_000).kind) }
        assertEquals(1, reads)
        repository.lyrics(uri, 190_000, forceRefresh = true)
        assertEquals(2, reads)
    }

    @Test fun aMissingSidecarCanBecomeAvailableAfterTheDownloadFinishes() = runTest(dispatcher) {
        var text: String? = null
        val repository = OfflineStreamingLyricsRepository({ text }, dispatcher)
        val uri = "content://media/external/video/media/42"
        assertEquals(StreamingLyricsKind.UNAVAILABLE, repository.lyrics(uri, 190_000).kind)
        text = lrc
        assertEquals(StreamingLyricsKind.SYNCED, repository.lyrics(uri, 190_000).kind)
    }
}
