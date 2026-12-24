package code.name.monkey.retromusic.streaming

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DebugFixtureStreamingRepositoryTest {
    @Test fun normalDebugHomeAndRadioDelegateMusicSearchIncludingItsCursor() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(DebugStreamingFixtures.PREFERENCES, Context.MODE_PRIVATE)
            .edit().clear().commit()
        val real = Catalogue()
        val repository = DebugFixtureStreamingRepository(context, StreamingSettings(context), real)

        val first = repository.searchMusicPage("canciones populares")
        val next = repository.searchMusicPage("Imagine Dragons", "music-page-2")

        assertEquals(real.page, first)
        assertEquals(real.page, next)
        assertEquals(listOf("canciones populares" to null, "Imagine Dragons" to "music-page-2"), real.queries)
    }

    @Test fun explicitQaFixturesStayOfflineForMusicDiscoveryAndEndAfterOnePage() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(DebugStreamingFixtures.PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(DebugStreamingFixtures.ENABLED, true).commit()
        val real = Catalogue()
        val repository = DebugFixtureStreamingRepository(context, StreamingSettings(context), real)

        assertEquals(DebugStreamingFixtures.catalogue, repository.searchMusicPage("music").tracks)
        assertTrue(repository.searchMusicPage("music", "next").tracks.isEmpty())
        assertTrue(repository.searchMusicPage(" ").tracks.isEmpty())
        assertTrue(real.queries.isEmpty())
    }

    private class Catalogue : StreamingRepository {
        val queries = mutableListOf<Pair<String, String?>>()
        val page = StreamingSearchResultsPage(listOf(
            StreamingTrack("dQw4w9WgXcQ", "Song", "Artist", 180_000, null)
        ), "next-music-page")

        override suspend fun search(query: String): List<StreamingTrack> = error("Music must keep its own catalogue")
        override suspend fun searchMusicPage(query: String, continuation: String?): StreamingSearchResultsPage {
            queries += query to continuation
            return page
        }
        override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio = error("No playback expected")
        override fun invalidate(videoId: String) = Unit
    }
}
