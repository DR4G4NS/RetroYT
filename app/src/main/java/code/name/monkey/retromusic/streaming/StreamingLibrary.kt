package code.name.monkey.retromusic.streaming

/** Catalogue metadata only: the library never retains expiring audio URLs or account credentials. */
data class StreamingLibrarySnapshot(
    val isLoaded: Boolean = false,
    val favorites: List<StreamingTrack> = emptyList(),
    val recentlyPlayed: List<StreamingHistoryEntry> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    val playlists: List<StreamingPlaylist> = emptyList(),
    val playback: StreamingPlaybackSnapshot = StreamingPlaybackSnapshot(),
    val recoveredFromCorruption: Boolean = false,
    val pendingFavoriteChanges: List<StreamingFavoriteChange> = emptyList()
) {
    fun isFavorite(videoId: String): Boolean = favorites.any { it.id == videoId }
    fun favoriteChange(videoId: String, accountKey: String?): StreamingFavoriteChange? =
        pendingFavoriteChanges.firstOrNull { it.videoId == videoId && it.accountKey == accountKey }
}

/** A durable intent, scoped to the account that was selected when the heart was pressed. */
data class StreamingFavoriteChange(
    val videoId: String,
    val accountKey: String,
    val favorite: Boolean,
    val revision: Long,
    val failure: StreamingFavoriteSyncFailure? = null
)

enum class StreamingFavoriteSyncFailure { NETWORK, TIMEOUT, SESSION_EXPIRED, ACCESS_DENIED, PROVIDER, INVALID_RESPONSE }

/** Account credentials remain owned by the provider; the library only exchanges catalogue IDs. */
interface StreamingFavoriteAccount {
    val selectedAccountKey: String?
    suspend fun setYouTubeFavorite(videoId: String, favorite: Boolean, accountKey: String): StreamingFavoriteSyncFailure?
}

/** Schedules only durable catalogue intents; credentials and account names never enter work data. */
interface StreamingFavoriteSyncScheduler {
    fun schedule(accountKey: String)
    fun cancel(accountKey: String)
}

internal fun StreamingFavoriteSyncFailure.isPermanentFavoriteFailure(): Boolean =
    this == StreamingFavoriteSyncFailure.ACCESS_DENIED || this == StreamingFavoriteSyncFailure.INVALID_RESPONSE

internal fun favoriteChangesNeedBackgroundSync(changes: List<StreamingFavoriteChange>, accountKey: String): Boolean =
    changes.any { it.accountKey == accountKey && it.failure?.isPermanentFavoriteFailure() != true }

data class StreamingHistoryEntry(
    val track: StreamingTrack,
    val lastPlayedAtMs: Long
)

data class StreamingPlaylist(
    val id: String,
    val name: String,
    val tracks: List<StreamingTrack> = emptyList(),
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val trackCount: Int = tracks.size,
    val remoteImport: StreamingRemoteImport? = null
)

/** Import checkpoints contain catalogue metadata and a browse cursor, never an OAuth token. */
data class StreamingRemoteImport(
    val remotePlaylistId: String,
    val accountKey: String,
    val nextPageToken: String? = null,
    val pageTrackCounts: List<Int> = emptyList(),
    val complete: Boolean = false,
    val pageIds: List<Int> = emptyList(),
    val failed: Boolean = false
)

data class StreamingPlaylistTracksPage(
    val tracks: List<StreamingTrack>, val nextOffset: Int?, val offset: Int = 0
)

/** A removed playback anchor requires opening the changed playlist again, not skipping a song. */
class StreamingPlaylistChangedException : java.io.IOException("Playlist changed; reopen the playlist")

/** Restored sessions start paused; playback intent and signed URLs are deliberately absent. */
data class StreamingPlaybackSnapshot(
    val tracks: List<StreamingTrack> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0,
    val repeatMode: Int = 0,
    val shuffleEnabled: Boolean = false,
    val shuffleMode: StreamingShuffleMode = if (shuffleEnabled) StreamingShuffleMode.RANDOM else StreamingShuffleMode.OFF,
    val shuffleSeed: Long = 0L,
    val shuffleOrder: List<Int> = emptyList(),
    val queueFeed: StreamingQueueFeed? = null
)

internal object StreamingLibraryLimits {
    const val FAVORITES = 1_000
    const val FAVORITE_CHANGES = 2_000
    const val RECENTLY_PLAYED = 100
    const val SEARCH_HISTORY = 30
    const val PLAYLISTS = 500
    const val PLAYLIST_TRACKS = 1_000
    const val QUEUE = 1_000
    const val IMPORT_PREVIEW = 20
    const val IMPORT_PAGE_TRACKS = 1_000
    const val IMPORT_PAGES = 10_000
    const val IMPORT_PAGE_FILES = 1_000_000
    const val FILE_BYTES = 8 * 1024 * 1024
}
