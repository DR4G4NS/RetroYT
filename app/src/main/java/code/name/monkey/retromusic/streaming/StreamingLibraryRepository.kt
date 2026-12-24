package code.name.monkey.retromusic.streaming

import code.name.monkey.retromusic.db.ListeningDao
import code.name.monkey.retromusic.wrapped.PlayerHistory
import code.name.monkey.retromusic.wrapped.listenedAt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Small, bounded online-library metadata lives separately from the local MediaStore/Room library.
 * All reads, JSON work and atomic writes run on IO, serialized through one application singleton.
 * State changes become visible only after the write succeeds; callers can report storage failures.
 */
class StreamingLibraryRepository internal constructor(
    private val storage: StreamingLibraryStorage,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val playbackStorage: StreamingLibraryStorage? = null,
    private val playlistPages: StreamingPlaylistPageStorage = MemoryStreamingPlaylistPageStorage(),
    private val favoriteAccount: StreamingFavoriteAccount? = null,
    private val favoriteSyncScheduler: StreamingFavoriteSyncScheduler? = null,
    private val automaticFavoriteSync: () -> Boolean = { true },
    private val playlistsStorage: StreamingLibraryStorage? = null,
    private val cursorStorage: StreamingLibraryStorage? = null,
    private val listeningDao: ListeningDao? = null
) {
    constructor(file: File, favoriteAccount: StreamingFavoriteAccount? = null,
        favoriteSyncScheduler: StreamingFavoriteSyncScheduler? = null,
        listeningDao: ListeningDao? = null,
        automaticFavoriteSync: () -> Boolean = { true }) : this(
        listeningDao = listeningDao,
        storage = AtomicStreamingLibraryStorage(file),
        playbackStorage = AtomicStreamingLibraryStorage(File(file.path + ".playback")),
        cursorStorage = AtomicStreamingLibraryStorage(File(file.path + ".cursor")),
        playlistPages = FileStreamingPlaylistPageStorage(File(file.path + ".pages")),
        playlistsStorage = AtomicStreamingLibraryStorage(File(file.path + ".playlists")),
        favoriteAccount = favoriteAccount,
        favoriteSyncScheduler = favoriteSyncScheduler,
        automaticFavoriteSync = automaticFavoriteSync
    )

    private val mutex = Mutex()
    private val favoriteSyncMutex = Mutex()
    private var favoriteRevision = 0L
    private val discardingRevisions = ConcurrentHashMap<Any, Pair<String, Long>>()
    private val mutableState = MutableStateFlow(StreamingLibrarySnapshot())
    val state = mutableState.asStateFlow()
    private var queueFingerprint: String? = null
    private var importedIdCache: Pair<String, MutableSet<String>>? = null

    suspend fun load(): StreamingLibrarySnapshot = withContext(dispatcher) {
        mutex.withLock { loadLocked() }
    }

    suspend fun toggleFavorite(track: StreamingTrack, syncImmediately: Boolean = true): Boolean {
        val safeTrack = requireTrack(track)
        val accountKey = favoriteAccount?.selectedAccountKey
        val updated = update { current ->
            val favorite = current.isFavorite(safeTrack.id)
            if (!favorite) check(current.favorites.size < StreamingLibraryLimits.FAVORITES) {
                "The favorites library is full"
            }
            current.copy(favorites = if (favorite) {
                current.favorites.filterNot { it.id == safeTrack.id }
            } else listOf(safeTrack) + current.favorites,
                pendingFavoriteChanges = favoriteChanges(current, safeTrack.id, !favorite, accountKey))
        }.isFavorite(safeTrack.id)
        scheduleFavoriteSync(accountKey)
        if (syncImmediately) syncFavorites()
        return updated
    }

    suspend fun setFavorite(track: StreamingTrack, favorite: Boolean, syncImmediately: Boolean = true) {
        val safeTrack = requireTrack(track)
        val accountKey = favoriteAccount?.selectedAccountKey
        update { current ->
            if (favorite) {
                check(current.isFavorite(safeTrack.id) ||
                    current.favorites.size < StreamingLibraryLimits.FAVORITES) {
                    "The favorites library is full"
                }
            }
            current.copy(favorites = if (favorite) {
                listOf(safeTrack) + current.favorites.filterNot { it.id == safeTrack.id }
            } else current.favorites.filterNot { it.id == safeTrack.id },
                pendingFavoriteChanges = favoriteChanges(current, safeTrack.id, favorite, accountKey))
        }
        scheduleFavoriteSync(accountKey)
        if (syncImmediately) syncFavorites()
    }

    /** App startup recovers committed intents even if the process died before work was enqueued. */
    suspend fun schedulePendingFavoriteSync() {
        load().pendingFavoriteChanges.map { it.accountKey }.distinct().forEach(::scheduleFavoriteSync)
    }

    private fun scheduleFavoriteSync(accountKey: String?) {
        accountKey ?: return
        if (!automaticFavoriteSync()) return
        // WorkManager availability cannot undo a favorite that has already committed to disk.
        try { favoriteSyncScheduler?.schedule(accountKey) } catch (_: Exception) { }
    }

    /** Retries durable likes after reconnection. A response cannot acknowledge a newer heart tap. */
    suspend fun syncFavorites(maxChanges: Int = 50, retryPermanentFailures: Boolean = true,
        force: Boolean = false, expectedAccountKey: String? = null) = withContext(dispatcher) {
        require(maxChanges in 1..StreamingLibraryLimits.FAVORITE_CHANGES)
        if (!force && !automaticFavoriteSync()) return@withContext
        val account = favoriteAccount ?: return@withContext
        favoriteSyncMutex.withLock {
            val accountKey = account.selectedAccountKey ?: return@withLock
            if (expectedAccountKey != null && accountKey != expectedAccountKey) return@withLock
            val attempted = HashSet<Pair<String, Long>>()
            repeat(maxChanges) {
                currentCoroutineContext().ensureActive()
                if (!force && !automaticFavoriteSync()) return@withLock
                if (account.selectedAccountKey != accountKey) return@withLock
                val change = load().pendingFavoriteChanges.lastOrNull {
                    it.accountKey == accountKey && (it.videoId to it.revision) !in attempted &&
                        it.revision > (discardingRevisions.values.filter { value -> value.first == accountKey }
                            .maxOfOrNull { value -> value.second } ?: Long.MIN_VALUE) &&
                        (retryPermanentFailures || it.failure?.isPermanentFavoriteFailure() != true)
                }
                    ?: return@withLock
                attempted.add(change.videoId to change.revision)
                val failure = try {
                    account.setYouTubeFavorite(change.videoId, change.favorite, accountKey)
                } catch (cancelled: CancellationException) {
                    // The server might have accepted the request. Retrying the same desired state is safe.
                    throw cancelled
                } catch (_: Exception) {
                    StreamingFavoriteSyncFailure.NETWORK
                }
                try {
                    update { current -> current.copy(pendingFavoriteChanges = current.pendingFavoriteChanges.mapNotNull {
                        if (it.accountKey != change.accountKey || it.videoId != change.videoId || it.revision != change.revision) it
                        else failure?.let { reason -> it.copy(failure = reason) }
                    }) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    // Keep the committed intent if acknowledging it fails on disk; do not undo a saved favorite.
                    return@withLock
                }
                if (failure != null && !failure.isPermanentFavoriteFailure()) return@withLock
            }
        }
    }

    /** Keeps on-device favorites; only unsent account changes are discarded. */
    suspend fun discardPendingFavoriteChanges(accountKey: String) = withContext(dispatcher) {
        require(accountKey.matches(Regex("[a-f0-9]{64}")))
        val cutoff = load().pendingFavoriteChanges.filter { it.accountKey == accountKey }
            .maxOfOrNull { it.revision } ?: return@withContext
        val discard = Any()
        discardingRevisions[discard] = accountKey to cutoff
        try {
            try { favoriteSyncScheduler?.cancel(accountKey) } catch (_: Exception) { }
            favoriteSyncMutex.withLock {
                update { current -> current.copy(pendingFavoriteChanges = current.pendingFavoriteChanges.filterNot {
                    it.accountKey == accountKey && it.revision <= cutoff
                }) }
            }
        } finally {
            discardingRevisions.remove(discard)
        }
        // Cancellation can also remove work enqueued by a newer heart tap. Keep those
        // retained revisions scheduled after the discard, respecting the automatic policy.
        if (mutableState.value.pendingFavoriteChanges.any {
                it.accountKey == accountKey && it.revision > cutoff
            }) scheduleFavoriteSync(accountKey)
    }

    /** Importing existing remote likes must never produce write requests back to YouTube. */
    suspend fun mergeYouTubeFavorites(tracks: List<StreamingTrack>, accountKey: String) {
        require(accountKey.matches(Regex("[a-f0-9]{64}")))
        val safe = tracks.map(::requireTrack).distinctBy { it.id }
        update { current ->
            val removedLocally = current.pendingFavoriteChanges.filter {
                it.accountKey == accountKey && !it.favorite
            }.mapTo(HashSet()) { it.videoId }
            current.copy(favorites = (current.favorites + safe.filterNot { it.id in removedLocally })
                .distinctBy { it.id }.take(StreamingLibraryLimits.FAVORITES))
        }
    }

    private fun favoriteChanges(current: StreamingLibrarySnapshot, videoId: String,
        favorite: Boolean, accountKey: String?): List<StreamingFavoriteChange> {
        // Guest hearts only change the on-device library. They cannot revoke a durable
        // intent created while another account was selected.
        if (accountKey == null) return current.pendingFavoriteChanges
        require(accountKey.matches(Regex("[a-f0-9]{64}")))
        val remaining = current.pendingFavoriteChanges.filterNot { it.videoId == videoId && it.accountKey == accountKey }
        check(remaining.size < StreamingLibraryLimits.FAVORITE_CHANGES) { "Too many pending YouTube likes" }
        val revision = maxOf(favoriteRevision, current.pendingFavoriteChanges.maxOfOrNull { it.revision } ?: 0L) + 1L
        check(revision in 1 until Long.MAX_VALUE) { "Invalid favorite revision" }
        favoriteRevision = revision
        return listOf(StreamingFavoriteChange(videoId, accountKey, favorite, revision)) + remaining
    }

    suspend fun recordPlayback(track: StreamingTrack) {
        val safeTrack = requireTrack(track)
        val time = timestamp()
        update(onCommitted = { listeningDao?.record(safeTrack.listenedAt(time)) }) { current ->
            current.copy(recentlyPlayed = (listOf(StreamingHistoryEntry(safeTrack, time)) +
                current.recentlyPlayed.filterNot { it.track.id == safeTrack.id })
                .take(StreamingLibraryLimits.RECENTLY_PLAYED))
        }
    }

    suspend fun clearHistory() {
        update(onCommitted = { listeningDao?.clear(PlayerHistory.RETRO_YT.key) }) {
            it.copy(recentlyPlayed = emptyList())
        }
    }

    suspend fun rememberSearch(query: String) {
        val normalized = StreamingLibraryCodec.normalizeQuery(query)
        if (normalized.isBlank()) return
        update { current -> current.copy(searchHistory = (
            listOf(normalized) + current.searchHistory.filterNot {
                it.equals(normalized, ignoreCase = true)
            }).take(StreamingLibraryLimits.SEARCH_HISTORY)) }
    }

    suspend fun removeSearch(query: String) {
        val normalized = StreamingLibraryCodec.normalizeQuery(query)
        update { current -> current.copy(searchHistory = current.searchHistory.filterNot {
            it.equals(normalized, ignoreCase = true)
        }) }
    }

    suspend fun clearSearchHistory() {
        update { it.copy(searchHistory = emptyList()) }
    }

    suspend fun createPlaylist(name: String): StreamingPlaylist = createPlaylist(name, emptyList())

    /** Saves an entire queue with one atomic write; invalid input cannot create a partial playlist. */
    suspend fun createPlaylist(name: String, tracks: List<StreamingTrack>): StreamingPlaylist {
        val normalized = requireName(name)
        val id = newId()
        val result = update { current ->
            check(current.playlists.size < StreamingLibraryLimits.PLAYLISTS) {
                "The playlist library is full"
            }
            requireUniqueName(current, normalized)
            val safeTracks = tracks.map(::requireTrack).distinctBy { it.id }
            check(safeTracks.size <= StreamingLibraryLimits.PLAYLIST_TRACKS) {
                "The playlist is full"
            }
            val time = timestamp()
            current.copy(playlists = current.playlists + StreamingPlaylist(
                id = id, name = normalized, tracks = safeTracks, createdAtMs = time, updatedAtMs = time
            ))
        }
        return result.playlists.first { it.id == id }
    }

    suspend fun renamePlaylist(id: String, name: String) {
        val normalized = requireName(name)
        update { current ->
            requireUniqueName(current, normalized, exceptId = id)
            current.copy(playlists = current.playlists.map { playlist ->
                if (playlist.id == id && playlist.name != normalized) {
                    playlist.copy(name = normalized, updatedAtMs = timestamp())
                } else playlist
            })
        }
    }

    suspend fun deletePlaylist(id: String) {
        update { current -> current.copy(playlists = current.playlists.filterNot { it.id == id }) }
        withContext(dispatcher) { mutex.withLock {
            playlistPages.delete(id)
            if (importedIdCache?.first == id) importedIdCache = null
        } }
    }

    /** Resumes the same account/remote playlist; saved pages are not fetched again. */
    suspend fun beginRemoteImport(name: String, remotePlaylistId: String, accountKey: String,
        restart: Boolean = false): StreamingPlaylist {
        val normalized = requireName(name)
        require(remotePlaylistId.matches(Regex("[A-Za-z0-9_-]{1,150}")))
        require(accountKey.matches(Regex("[a-f0-9]{64}")))
        var selectedId: String? = null
        val snapshot = update { current ->
            val existing = current.playlists.lastOrNull {
                it.remoteImport?.remotePlaylistId == remotePlaylistId && it.remoteImport.accountKey == accountKey
            }
            if (existing != null && !restart) {
                selectedId = existing.id
                return@update current
            }
            check(current.playlists.size < StreamingLibraryLimits.PLAYLISTS) { "The playlist library is full" }
            val id = newId()
            selectedId = id
            var uniqueName = normalized
            var suffix = 2
            while (current.playlists.any { it.name.equals(uniqueName, ignoreCase = true) }) {
                uniqueName = normalized.take(70) + " ($suffix)"
                suffix++
            }
            val time = timestamp()
            current.copy(playlists = current.playlists + StreamingPlaylist(
                id, uniqueName, createdAtMs = time, updatedAtMs = time,
                remoteImport = StreamingRemoteImport(remotePlaylistId, accountKey)
            ))
        }
        return snapshot.playlists.first { it.id == selectedId }
    }

    suspend fun markRemoteImportFailed(id: String) {
        update { current -> current.copy(playlists = current.playlists.map { playlist ->
            val checkpoint = playlist.remoteImport
            if (playlist.id != id || checkpoint == null || checkpoint.complete) playlist
            else playlist.copy(remoteImport = checkpoint.copy(failed = true))
        }) }
    }

    /** Page data commits before its cursor; an interrupted write can only leave an orphan page. */
    suspend fun appendRemoteImportPage(id: String, tracks: List<StreamingTrack>, nextPageToken: String?): StreamingPlaylist {
        require(tracks.size <= StreamingLibraryLimits.IMPORT_PAGE_TRACKS)
        require(nextPageToken == null || (nextPageToken.length in 1..16_384 && nextPageToken.all { it.code in 0x21..0x7e }))
        var acceptedIds: List<String> = emptyList()
        val snapshot = update(onCommitted = {
            importedIdCache?.takeIf { it.first == id }?.second?.addAll(acceptedIds)
        }) { current ->
            val playlist = current.playlists.firstOrNull { it.id == id }
                ?: throw IllegalStateException("Playlist no longer exists")
            val checkpoint = requireNotNull(playlist.remoteImport)
            check(!checkpoint.complete) { "Playlist import already completed" }
            check(checkpoint.pageTrackCounts.size < StreamingLibraryLimits.IMPORT_PAGES) { "Too many playlist pages" }
            val known = importedIdsLocked(playlist)
            val safe = tracks.map(::requireTrack).distinctBy { it.id }.filterNot { it.id in known }
            acceptedIds = safe.map { it.id }
            val pageIds = checkpoint.storedPageIds()
            val newPage = (pageIds.maxOrNull() ?: -1) + 1
            playlistPages.write(id, newPage, safe)
            val next = checkpoint.copy(nextPageToken = nextPageToken,
                pageTrackCounts = checkpoint.pageTrackCounts + safe.size, complete = nextPageToken == null,
                pageIds = pageIds + newPage, failed = false)
            current.copy(playlists = current.playlists.map {
                if (it.id != id) it else it.copy(
                    tracks = (it.tracks + safe).take(StreamingLibraryLimits.IMPORT_PREVIEW),
                    trackCount = next.pageTrackCounts.sum(), remoteImport = next, updatedAtMs = timestamp()
                )
            })
        }
        return snapshot.playlists.first { it.id == id }
    }

    suspend fun playlistTracksPage(id: String, offset: Int = 0, limit: Int = 100): StreamingPlaylistTracksPage =
        withContext(dispatcher) { mutex.withLock {
            require(offset >= 0 && limit in 1..StreamingLibraryLimits.IMPORT_PAGE_TRACKS)
            val playlist = loadLocked().playlists.firstOrNull { it.id == id }
                ?: return@withLock StreamingPlaylistTracksPage(emptyList(), null, offset)
            readPlaylistTracksPageLocked(playlist, offset, limit)
        } }

    /** The source anchor survives edits to both the visible playlist and the player's queue. */
    suspend fun playlistTracksPageForPlayback(
        id: String, offset: Int, anchorTrackId: String?, limit: Int = 100
    ): StreamingPlaylistTracksPage = withContext(dispatcher) { mutex.withLock {
        require(offset >= 0 && limit in 1..StreamingLibraryLimits.IMPORT_PAGE_TRACKS)
        val playlist = loadLocked().playlists.firstOrNull { it.id == id }
            ?: throw StreamingPlaylistChangedException()
        if (anchorTrackId == null) {
            if (offset != 0) throw StreamingPlaylistChangedException()
            return@withLock readPlaylistTracksPageLocked(playlist, 0, limit)
        }
        if (!StreamingUrls.isVideoId(anchorTrackId)) throw StreamingPlaylistChangedException()
        val previous = if (offset > 0) readPlaylistTracksPageLocked(playlist, offset - 1, 1).tracks.firstOrNull() else null
        val actualOffset = if (previous?.id == anchorTrackId) offset else {
            findPlaylistTrackOffsetLocked(playlist, anchorTrackId)?.plus(1)
                ?: throw StreamingPlaylistChangedException()
        }
        readPlaylistTracksPageLocked(playlist, actualOffset, limit)
    } }

    private fun readPlaylistTracksPageLocked(
        playlist: StreamingPlaylist, offset: Int, limit: Int
    ): StreamingPlaylistTracksPage {
        val checkpoint = playlist.remoteImport
        if (checkpoint == null) {
            val tracks = playlist.tracks.drop(offset).take(limit)
            return StreamingPlaylistTracksPage(tracks,
                (offset + tracks.size).takeIf { it < playlist.tracks.size }, offset)
        }
        val result = ArrayList<StreamingTrack>(limit)
        val pageIds = checkpoint.storedPageIds()
        var skipped = 0
        for ((page, count) in checkpoint.pageTrackCounts.withIndex()) {
            if (skipped + count <= offset) { skipped += count; continue }
            val values = playlistPages.read(playlist.id, pageIds[page])
            check(values.size == count) { "Invalid imported playlist page" }
            result.addAll(values.drop((offset - skipped).coerceAtLeast(0)).take(limit - result.size))
            skipped += count
            if (result.size == limit) break
        }
        return StreamingPlaylistTracksPage(result, (offset + result.size).takeIf { it < playlist.trackCount }, offset)
    }

    private fun findPlaylistTrackOffsetLocked(playlist: StreamingPlaylist, trackId: String): Int? {
        val checkpoint = playlist.remoteImport
            ?: return playlist.tracks.indexOfFirst { it.id == trackId }.takeIf { it >= 0 }
        val pageIds = checkpoint.storedPageIds()
        var skipped = 0
        for ((page, count) in checkpoint.pageTrackCounts.withIndex()) {
            if (count == 0) continue
            val tracks = playlistPages.read(playlist.id, pageIds[page])
            check(tracks.size == count) { "Invalid imported playlist page" }
            val index = tracks.indexOfFirst { it.id == trackId }
            if (index >= 0) return skipped + index
            skipped += count
        }
        return null
    }

    private fun importedIdsLocked(playlist: StreamingPlaylist): MutableSet<String> {
        importedIdCache?.takeIf { it.first == playlist.id }?.let { return it.second }
        val ids = HashSet<String>()
        playlist.remoteImport?.pageTrackCounts?.forEachIndexed { page, count ->
            val tracks = playlistPages.read(playlist.id, playlist.remoteImport.storedPageIds()[page])
            check(tracks.size == count) { "Invalid imported playlist page" }
            tracks.forEach { ids.add(it.id) }
        }
        return ids.also { importedIdCache = playlist.id to it }
    }

    suspend fun addToPlaylist(id: String, track: StreamingTrack) {
        val safeTrack = requireTrack(track)
        update(onCommitted = {
            importedIdCache?.takeIf { it.first == id }?.second?.add(safeTrack.id)
        }) { current ->
            require(current.playlists.any { it.id == id }) { "Playlist no longer exists" }
            current.copy(playlists = current.playlists.map { playlist ->
                if (playlist.id != id) return@map playlist
                playlist.remoteImport?.let { checkpoint ->
                    check(checkpoint.complete) { "Finish the import before editing this playlist" }
                    if (safeTrack.id in importedIdsLocked(playlist)) return@map playlist
                    check(checkpoint.pageTrackCounts.size < StreamingLibraryLimits.IMPORT_PAGES) { "Too many playlist pages" }
                    val pageIds = checkpoint.storedPageIds()
                    val newPage = (pageIds.maxOrNull() ?: -1) + 1
                    playlistPages.write(id, newPage, listOf(safeTrack))
                    return@map playlist.copy(
                        tracks = (playlist.tracks + safeTrack).take(StreamingLibraryLimits.IMPORT_PREVIEW),
                        trackCount = playlist.trackCount + 1,
                        remoteImport = checkpoint.copy(pageTrackCounts = checkpoint.pageTrackCounts + 1,
                            pageIds = pageIds + newPage),
                        updatedAtMs = timestamp()
                    )
                }
                val existingIndex = playlist.tracks.indexOfFirst { it.id == safeTrack.id }
                check(existingIndex >= 0 ||
                    playlist.tracks.size < StreamingLibraryLimits.PLAYLIST_TRACKS) {
                    "The playlist is full"
                }
                val tracks = if (existingIndex >= 0) playlist.tracks.map {
                    if (it.id == safeTrack.id) safeTrack else it
                } else playlist.tracks + safeTrack
                if (tracks == playlist.tracks) playlist
                else playlist.copy(tracks = tracks, trackCount = tracks.size, updatedAtMs = timestamp())
            })
        }
    }

    suspend fun removeFromPlaylist(id: String, videoId: String) {
        update(onCommitted = {
            importedIdCache?.takeIf { it.first == id }?.second?.remove(videoId)
        }) { current -> current.copy(playlists = current.playlists.map { playlist ->
            if (playlist.id != id) return@map playlist
            val checkpoint = playlist.remoteImport
            if (checkpoint != null) {
                check(checkpoint.complete) { "Finish the import before editing this playlist" }
                for ((page, count) in checkpoint.pageTrackCounts.withIndex()) {
                    val pageIds = checkpoint.storedPageIds()
                    val values = playlistPages.read(id, pageIds[page])
                    check(values.size == count) { "Invalid imported playlist page" }
                    if (values.none { it.id == videoId }) continue
                    val reduced = values.filterNot { it.id == videoId }
                    val newPage = (pageIds.maxOrNull() ?: -1) + 1
                    playlistPages.write(id, newPage, reduced)
                    val next = checkpoint.copy(pageTrackCounts = checkpoint.pageTrackCounts.mapIndexed { index, size ->
                        if (index == page) reduced.size else size
                    }, pageIds = pageIds.mapIndexed { index, value -> if (index == page) newPage else value })
                    return@map playlist.copy(tracks = importedPreviewLocked(id, next),
                        trackCount = next.pageTrackCounts.sum(), remoteImport = next, updatedAtMs = timestamp())
                }
                return@map playlist
            }
            val tracks = playlist.tracks.filterNot { it.id == videoId }
            if (tracks == playlist.tracks) playlist else playlist.copy(tracks = tracks,
                trackCount = tracks.size, updatedAtMs = timestamp())
        }) }
    }

    private fun importedPreviewLocked(id: String, checkpoint: StreamingRemoteImport): List<StreamingTrack> {
        val preview = ArrayList<StreamingTrack>(StreamingLibraryLimits.IMPORT_PREVIEW)
        for ((page, count) in checkpoint.pageTrackCounts.withIndex()) {
            if (count == 0) continue
            val tracks = playlistPages.read(id, checkpoint.storedPageIds()[page])
            check(tracks.size == count) { "Invalid imported playlist page" }
            preview.addAll(tracks.take(StreamingLibraryLimits.IMPORT_PREVIEW - preview.size))
            if (preview.size == StreamingLibraryLimits.IMPORT_PREVIEW) break
        }
        return preview
    }

    private fun StreamingRemoteImport.storedPageIds(): List<Int> =
        pageIds.takeIf { it.size == pageTrackCounts.size } ?: pageTrackCounts.indices.toList()

    suspend fun savePlayback(snapshot: StreamingPlaybackSnapshot) {
        update(playbackOnly = true) {
            it.copy(playback = StreamingLibraryCodec.sanitizePlayback(snapshot))
        }
    }

    private suspend fun update(
        playbackOnly: Boolean = false,
        onCommitted: (() -> Unit)? = null,
        onRollback: (() -> Unit)? = null,
        transform: (StreamingLibrarySnapshot) -> StreamingLibrarySnapshot
    ): StreamingLibrarySnapshot = withContext(dispatcher) {
        mutex.withLock {
            val current = loadLocked()
            try {
                val next = transform(current)
                if (next != current) {
                    if (playbackOnly && playbackStorage != null) {
                        // Frequent progress checkpoints must not rewrite thousands of saved songs.
                        val value = next.playback
                        val currentFingerprint = queueFingerprint
                        if (cursorStorage != null && currentFingerprint != null &&
                            current.playback.copy(index = value.index, positionMs = value.positionMs) == value) {
                            cursorStorage.write("$currentFingerprint:${value.index}:${value.positionMs}")
                        } else {
                            val encoded = encodePlayback(value)
                            playbackStorage.write(encoded)
                            queueFingerprint = fingerprint(encoded)
                        }
                    } else {
                        if (playlistsStorage != null && next.playlists != current.playlists) {
                            playlistsStorage.write(StreamingLibraryCodec.encode(
                                StreamingLibrarySnapshot(playlists = next.playlists)))
                        }
                        val persisted = coreSnapshot(next)
                        if (persisted != coreSnapshot(current)) storage.write(StreamingLibraryCodec.encode(persisted))
                    }
                    mutableState.value = next
                    onCommitted?.invoke()
                }
                next
            } catch (failure: Exception) {
                try { onRollback?.invoke() } catch (_: Exception) {
                    throw java.io.IOException("Cannot restore playlist page")
                }
                throw failure
            }
        }
    }

    private fun loadLocked(): StreamingLibrarySnapshot {
        if (mutableState.value.isLoaded) return mutableState.value
        val metadata = decodeStorage(storage)
        var restored = metadata.snapshot ?: StreamingLibrarySnapshot(recoveredFromCorruption = metadata.corrupted)
        val embedded = restored
        if (playlistsStorage != null) {
            val collections = decodeStorage(playlistsStorage)
            restored = restored.copy(recoveredFromCorruption = restored.recoveredFromCorruption || collections.corrupted)
            if (collections.snapshot != null) {
                restored = restored.copy(playlists = collections.snapshot.playlists)
            } else if (restored.playlists.isNotEmpty() || collections.corrupted) {
                playlistsStorage.write(StreamingLibraryCodec.encode(StreamingLibrarySnapshot(playlists = restored.playlists)))
            }
        }
        if (playbackStorage != null) {
            val decodedPlayback = decodeStorage(playbackStorage, identify = cursorStorage != null)
            restored = restored.copy(recoveredFromCorruption = restored.recoveredFromCorruption || decodedPlayback.corrupted)
            if (decodedPlayback.snapshot != null) {
                queueFingerprint = decodedPlayback.fingerprint
                val saved = decodedPlayback.snapshot.playback
                val parts = try { cursorStorage?.read()?.split(':', limit = 3) }
                    catch (_: IOException) { null }
                val index = parts?.getOrNull(1)?.toIntOrNull()
                val position = parts?.getOrNull(2)?.toLongOrNull()
                restored = restored.copy(playback = if (parts?.firstOrNull() == queueFingerprint &&
                    index != null && index in saved.tracks.indices && position != null && position >= 0) {
                    val duration = saved.tracks[index].durationMs
                    saved.copy(index = index, positionMs = if (duration > 0) position.coerceAtMost(duration) else position)
                } else saved)
            } else {
                if (restored.playback != StreamingPlaybackSnapshot() || decodedPlayback.corrupted) {
                    // Migrate an embedded queue before a later metadata write omits that field.
                    playbackStorage.write(encodePlayback(restored.playback))
                }
            }
        }
        // Commit sidecars first. A crash or full disk leaves the original embedded data
        // readable, and later hearts/history checkpoints never rewrite large playlists.
        if (coreSnapshot(embedded) != embedded) storage.write(StreamingLibraryCodec.encode(coreSnapshot(restored)))
        // Seed before the first write can evict an old entry. Only one dated play is known per ID.
        listeningDao?.let { dao ->
            val today = java.time.LocalDate.now()
            val range = today.withDayOfYear(1).toString()..today.toString()
            try {
                dao.seed(restored.recentlyPlayed.map { it.track.listenedAt(it.lastPlayedAtMs, partial = true) }
                    .filter { it.day in range })
            } catch (_: android.database.sqlite.SQLiteException) {
                // The JSON library and queue remain usable even if statistics storage is full.
            }
        }
        return restored.copy(isLoaded = true).also { mutableState.value = it }
    }

    private fun coreSnapshot(snapshot: StreamingLibrarySnapshot) = snapshot.copy(
        playlists = if (playlistsStorage != null) emptyList() else snapshot.playlists,
        playback = if (playbackStorage != null) StreamingPlaybackSnapshot() else snapshot.playback)

    private data class LoadedStorage(val snapshot: StreamingLibrarySnapshot? = null, val corrupted: Boolean = false,
        val fingerprint: String? = null)

    private fun fingerprint(value: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun decodeStorage(source: StreamingLibraryStorage, identify: Boolean = false): LoadedStorage {
        val encoded = source.read() ?: return LoadedStorage()
        StreamingLibraryCodec.decode(encoded)?.let { return LoadedStorage(it, fingerprint = if (identify) fingerprint(encoded) else null) }
        // Preserve the exact broken bytes before any mutation can replace them. If
        // preserving fails, loading fails too and callers cannot overwrite the file.
        val recovered = source.preserveCorruptAndReadPrevious()?.let(StreamingLibraryCodec::decode)
        return LoadedStorage(recovered?.copy(recoveredFromCorruption = true), corrupted = true)
    }

    private fun encodePlayback(playback: StreamingPlaybackSnapshot): String =
        StreamingLibraryCodec.encode(StreamingLibrarySnapshot(playback = playback), UUID.randomUUID().toString())

    private fun timestamp(): Long = now().coerceAtLeast(0L)

    private fun requireTrack(track: StreamingTrack): StreamingTrack =
        requireNotNull(StreamingLibraryCodec.sanitizeTrack(track)) { "Invalid YouTube track" }

    private fun requireName(name: String): String =
        StreamingLibraryCodec.normalizeName(name).also {
            require(it.isNotBlank()) { "Playlist name must not be empty" }
        }

    private fun requireUniqueName(
        current: StreamingLibrarySnapshot,
        name: String,
        exceptId: String? = null
    ) {
        require(current.playlists.none {
            it.id != exceptId && it.name.equals(name, ignoreCase = true)
        }) { "A playlist with this name already exists" }
    }
}
