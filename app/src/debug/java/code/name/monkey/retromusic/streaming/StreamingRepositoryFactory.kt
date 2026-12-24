package code.name.monkey.retromusic.streaming

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Debug defaults to the real provider; only a shell-authorized QA broadcast enables local fixtures. */
object StreamingRepositoryFactory {
    fun create(context: Context, settings: StreamingSettings): StreamingRepository =
        DebugFixtureStreamingRepository(context.applicationContext, settings)
}

internal class DebugFixtureStreamingRepository(
    context: Context,
    private val settings: StreamingSettings,
    private val real: StreamingRepository = NewPipeStreamingRepository(settings)
) : StreamingRepository {
    private val preferences = context.getSharedPreferences(DebugStreamingFixtures.PREFERENCES, Context.MODE_PRIVATE)
    private val directory = File(context.filesDir, DebugStreamingFixtures.DIRECTORY)

    override suspend fun search(query: String): List<StreamingTrack> {
        val fixtures = withContext(Dispatchers.IO) {
            if (preferences.getBoolean(DebugStreamingFixtures.ENABLED, false)) {
                if (query.isBlank()) emptyList() else DebugStreamingFixtures.catalogue
            } else null
        }
        return fixtures ?: real.search(query)
    }

    override suspend fun searchPage(query: String, continuation: String?): StreamingSearchResultsPage {
        val fixtures = withContext(Dispatchers.IO) {
            if (preferences.getBoolean(DebugStreamingFixtures.ENABLED, false)) {
                if (query.isBlank() || continuation != null) emptyList() else DebugStreamingFixtures.catalogue
            } else null
        }
        return fixtures?.let { StreamingSearchResultsPage(it) } ?: real.searchPage(query, continuation)
    }

    override suspend fun searchMusicPage(query: String, continuation: String?): StreamingSearchResultsPage {
        val fixtures = withContext(Dispatchers.IO) {
            if (preferences.getBoolean(DebugStreamingFixtures.ENABLED, false)) {
                if (query.isBlank() || continuation != null) emptyList() else DebugStreamingFixtures.catalogue
            } else null
        }
        return fixtures?.let { StreamingSearchResultsPage(it) } ?: real.searchMusicPage(query, continuation)
    }

    override suspend fun searchVideoPage(query: String, continuation: String?): StreamingSearchResultsPage =
        real.searchVideoPage(query, continuation)

    override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio =
        resolveAudioBlocking(videoId, settings.effectiveQuality())

    override fun resolveAudioBlocking(videoId: String, quality: StreamingQuality): ResolvedStreamingAudio {
        val fixture = DebugStreamingFixtures.catalogue.firstOrNull { it.id == videoId }
        if (preferences.getBoolean(DebugStreamingFixtures.ENABLED, false) && fixture != null) {
            val file = File(directory, "$videoId.wav")
            if (!file.isFile) throw StreamingException(StreamingFailure.UNAVAILABLE)
            return ResolvedStreamingAudio(
                url = file.toURI().toString(), mimeType = "audio/wav",
                bitrateKbps = DebugStreamingFixtures.BITRATE_KBPS,
                codec = "PCM 16-bit / 24 kHz mono (QA)",
                quality = quality
            )
        }
        return real.resolveAudioBlocking(videoId, quality)
    }

    override fun resolvePlaybackAudio(videoId: String, quality: StreamingQuality, withVideo: Boolean) =
        if (preferences.getBoolean(DebugStreamingFixtures.ENABLED, false)) resolveAudioBlocking(videoId, quality)
        else real.resolvePlaybackAudio(videoId, quality, withVideo)

    override fun prewarmAudio(videoId: String, quality: StreamingQuality) =
        if (preferences.getBoolean(DebugStreamingFixtures.ENABLED, false)) resolveAudioBlocking(videoId, quality)
        else real.prewarmAudio(videoId, quality)

    override fun invalidate(videoId: String) = real.invalidate(videoId)

    override fun invalidateSearch(query: String) = real.invalidateSearch(query)

    override suspend fun relatedTracksPage(seedId: String, continuation: String?): StreamingSearchResultsPage {
        if (preferences.getBoolean(DebugStreamingFixtures.ENABLED, false)) {
            return StreamingSearchResultsPage(DebugStreamingFixtures.catalogue.filter { it.id != seedId })
        }
        return real.relatedTracksPage(seedId, continuation)
    }

    override fun resolveVideoBlocking(videoId: String, quality: StreamingQuality): ResolvedStreamingVideo =
        real.resolveVideoBlocking(videoId, quality)

    override suspend fun downloadFormats(videoId: String): List<StreamingDownloadFormat> =
        real.downloadFormats(videoId)

    override suspend fun searchAlbums(query: String): List<StreamingAlbum> = real.searchAlbums(query)

    override suspend fun albumTracks(album: StreamingAlbum): StreamingAlbumTracks = real.albumTracks(album)

    override fun clearCache() = real.clearCache()
}

internal object DebugStreamingFixtures {
    const val ACTION = "code.name.monkey.retromusic.DEBUG_STREAMING_FIXTURES"
    const val PREFERENCES = "qa_streaming"
    const val ENABLED = "enabled"
    const val DIRECTORY = "qa-streaming-fixtures"
    const val SAMPLE_RATE = 24_000
    const val BITRATE_KBPS = SAMPLE_RATE * 16 / 1000

    val catalogue = listOf(
        StreamingTrack("QAalpha0001", "QA Alpha", "Local debug fixture", 90_000, null),
        StreamingTrack("QAbeta00001", "QA Beta", "Local debug fixture", 60_000, null),
        StreamingTrack("QAgamma0001", "QA Gamma", "Local debug fixture", 40_000, null)
    )
}
