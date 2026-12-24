package code.name.monkey.retromusic.streaming.account

import android.accounts.AccountManager
import android.accounts.Account
import android.accounts.AuthenticatorException
import android.accounts.OperationCanceledException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.Bundle
import android.os.Process
import android.util.Log
import androidx.core.net.toUri
import androidx.core.os.BundleCompat
import code.name.monkey.retromusic.BuildConfig
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingFavoriteAccount
import code.name.monkey.retromusic.streaming.StreamingFavoriteSyncFailure
import code.name.monkey.retromusic.streaming.StreamingFavoriteSyncScheduler
import code.name.monkey.retromusic.streaming.StreamingPlaylist
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingQueueFeed
import code.name.monkey.retromusic.streaming.StreamingQueueFeedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * ReVanced GmsCore's account bridge for YouTube playlists, lyrics and favorite synchronization.
 *
 * The system chooser selects the account. Passwords remain in GmsCore. Tokens remain in memory and
 * AccountManager's provider-owned cache; they are never forwarded to NewPipe or stored in Retro.
 */
class GmsCoreCompanion(context: Context,
    private val favoriteSyncScheduler: StreamingFavoriteSyncScheduler? = null) : StreamingFavoriteAccount {
    private val appContext = context.applicationContext
    private val accountManager get() = AccountManager.get(appContext)
    private val tokenClient = GmsCoreTokenClient(appContext)
    private val library = YouTubeAccountLibrary()
    private val mutableAccountState = MutableStateFlow(StreamingAccountState())
    val accountState = mutableAccountState.asStateFlow()
    private var selectedAccount: Account? = null
    private var accessToken: String? = null
    @Volatile private var generation = 0L
    private val selectionStore = AccountSelectionStore(File(appContext.noBackupFilesDir, "retro_yt_account"))
    private val selectionMutex = Mutex()
    private val tokenRefreshMutex = Mutex()
    private class TokenOperation(val generation: Long)
    private var tokenOperation: TokenOperation? = null
    private val hasAccountSession: Boolean
        get() = accessToken != null || tokenOperation?.generation == generation
    private var restorationAttempted = false
    private var playlistGeneration = 0L
    private var importJob: Job? = null
    private val playlistPageHistory = ArrayList<String?>()
    private data class PlaylistPageRequest(val more: Boolean, val previous: Boolean, val cursor: String?)
    private var failedPlaylistRequest: PlaylistPageRequest? = null
    override val selectedAccountKey: String? get() = mutableAccountState.value.accountKey

    /** No foreground consent is opened by a heart tap. An expired session stays visibly pending. */
    override suspend fun setYouTubeFavorite(videoId: String, favorite: Boolean,
        accountKey: String): StreamingFavoriteSyncFailure? = withContext(Dispatchers.Main.immediate) {
        val account = selectedAccount
        val token = accessToken
        if (account == null || token == null || selectedAccountKey != accountKey ||
            !mutableAccountState.value.connected) return@withContext StreamingFavoriteSyncFailure.SESSION_EXPIRED
        val requestGeneration = generation
        try {
            authorized(account, token, requestGeneration, authorize = {
                throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
            }) { library.setFavorite(it, videoId, favorite) }
            if (requestGeneration != generation) return@withContext StreamingFavoriteSyncFailure.SESSION_EXPIRED
            // An unlike disappears immediately from the currently open liked-music page.
            if (!favorite && mutableAccountState.value.selectedPlaylist?.kind == AccountPlaylistKind.LIKED_MUSIC) {
                mutableAccountState.value = mutableAccountState.value.copy(
                    tracks = mutableAccountState.value.tracks.filterNot { it.id == videoId })
            }
            null
        } catch (cancelled: CancellationException) {
            cancelRequest(requestGeneration)
            throw cancelled
        } catch (failure: Exception) {
            val reason = failureOf(failure)
            if (requestGeneration == generation && accountFailureEndsSession(reason, hasToken = hasAccountSession)) {
                publishRequestFailure(reason)
            }
            reason.toFavoriteFailure()
        }
    }

    /** Native lyrics supplement catalogue matching while the selected account session is valid. */
    suspend fun lyrics(videoId: String): String? = withContext(Dispatchers.Main.immediate) {
        val account = selectedAccount ?: return@withContext null
        val token = accessToken ?: return@withContext null
        val requestGeneration = generation
        try {
            val text = authorized(account, token, requestGeneration, authorize = {
                throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
            }) { library.lyrics(it, videoId) }
            text.takeIf { requestGeneration == generation }
        } catch (cancelled: CancellationException) {
            cancelRequest(requestGeneration)
            throw cancelled
        } catch (failure: Exception) {
            if (requestGeneration == generation && accountFailureEndsSession(failureOf(failure), hasToken = hasAccountSession)) {
                publishRequestFailure(failureOf(failure))
            }
            null
        }
    }

    /** The feed is read fresh for the selected account; no personalized rows are cached on disk. */
    suspend fun homeRecommendations(): List<StreamingTrack> = recommendationRequest(emptyList()) {
        library.homeRecommendations(it)
    }

    /** Account-ranked radio enriches autoplay without ever opening a provider consent screen. */
    suspend fun recommendations(videoId: String): List<StreamingTrack> = recommendationRequest(emptyList()) {
        library.recommendations(it, videoId)
    }

    internal suspend fun mix(seedId: String, cursor: YouTubeMixCursor?): YouTubeMixPage? =
        recommendationRequest<YouTubeMixPage?>(null) { library.mix(it, seedId, cursor) }

    private suspend fun <T> recommendationRequest(empty: T, request: suspend (String) -> T): T =
        withContext(Dispatchers.Main.immediate) {
            val account = selectedAccount ?: return@withContext empty
            val token = accessToken ?: return@withContext empty
            if (!mutableAccountState.value.connected) return@withContext empty
            val requestGeneration = generation
            try {
                val tracks = authorized(account, token, requestGeneration, authorize = {
                    throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
                }, request = request)
                if (requestGeneration == generation) tracks else empty
            } catch (cancelled: CancellationException) {
                cancelRequest(requestGeneration)
                throw cancelled
            } catch (failure: Exception) {
                val reason = failureOf(failure)
                if (requestGeneration == generation && accountFailureEndsSession(reason, hasToken = hasAccountSession)) {
                    publishRequestFailure(reason)
                }
                // Callers decide how to surface an unavailable feed; never mix account sessions.
                empty
            }
        }

    suspend fun restore(authorize: suspend (Intent) -> Unit, retry: Boolean = false) = withContext(Dispatchers.Main.immediate) {
        val restoreGeneration = generation
        if (mutableAccountState.value.loading) accountState.first { !it.loading }
        if (restoreGeneration != generation) return@withContext
        if (mutableAccountState.value.connected) {
            if (!mutableAccountState.value.libraryLoaded && !mutableAccountState.value.loading) refreshLibrary(authorize = authorize)
            return@withContext
        }
        if ((restorationAttempted && !retry) || mutableAccountState.value.connected || mutableAccountState.value.loading) return@withContext
        restorationAttempted = true
        val saved = try { withContext(Dispatchers.IO) { selectionMutex.withLock { selectionStore.read() } } }
            catch (_: IOException) { null }
        if (restoreGeneration != generation) return@withContext
        saved?.let {
            // Keep the saved account's pending changes visible even while offline or expired.
            mutableAccountState.value = mutableAccountState.value.copy(accountKey = sha256(it))
            connect(it, authorize)
        }
    }

    /** Restores only provider-cached access for a saved queue. Consent always remains in the UI. */
    suspend fun ensurePlaybackAccount(expectedKey: String): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!expectedKey.matches(Regex("[a-f0-9]{64}"))) return@withContext false
        selectedAccount?.let {
            if (sha256(it.name) != expectedKey) return@withContext false
            if (accessToken != null) return@withContext true
        }
        if (mutableAccountState.value.loading) return@withContext false
        val restoreGeneration = generation
        val name = try { withContext(Dispatchers.IO) { selectionMutex.withLock { selectionStore.read() } } }
            catch (_: IOException) { null } ?: return@withContext false
        if (restoreGeneration != generation) return@withContext false
        if (sha256(name) != expectedKey) return@withContext false
        val requestGeneration = ++generation
        val account = Account(name, ACCOUNT_TYPE)
        selectedAccount = account
        mutableAccountState.value = StreamingAccountState(loading = true, accountKey = expectedKey)
        try {
            sessionToken(account, requestGeneration, authorize = {
                throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
            })
            if (requestGeneration != generation) return@withContext false
            mutableAccountState.value = StreamingAccountState(connected = true, accountKey = expectedKey)
            true
        } catch (cancelled: CancellationException) {
            cancelRequest(requestGeneration, clearLibraryLoading = true)
            throw cancelled
        } catch (failure: Exception) {
            if (requestGeneration == generation) publishRequestFailure(failureOf(failure))
            false
        }
    }

    /** A background job must still match the persisted selection, even if an old token is cached. */
    suspend fun ensureFavoriteSyncAccount(expectedKey: String): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!expectedKey.matches(Regex("[a-f0-9]{64}"))) return@withContext false
        val restoreGeneration = generation
        val saved = try { withContext(Dispatchers.IO) { selectionMutex.withLock { selectionStore.read() } } }
            catch (_: IOException) { return@withContext false }
        if (restoreGeneration != generation) return@withContext false
        if (saved == null || sha256(saved) != expectedKey || mutableAccountState.value.loading ||
            (selectedAccountKey != null && selectedAccountKey != expectedKey)) return@withContext false
        ensurePlaybackAccount(expectedKey)
    }

    suspend fun connect(accountName: String, authorize: suspend (Intent) -> Unit) = withContext(Dispatchers.Main.immediate) {
        if (accountName.isBlank() || accountName.length > 320 || accountName.any(Char::isISOControl)) return@withContext
        val requestGeneration = ++generation
        val account = Account(accountName, ACCOUNT_TYPE)
        val previousAccountKey = selectedAccountKey
        if (previousAccountKey != null && previousAccountKey != sha256(account.name)) {
            try { favoriteSyncScheduler?.cancel(previousAccountKey) } catch (_: Exception) { }
        }
        val knownAccountKey = mutableAccountState.value.accountKey?.takeIf { it == sha256(account.name) }
        selectedAccount = account
        restorationAttempted = true
        accessToken = null
        mutableAccountState.value = StreamingAccountState(loading = true, accountKey = knownAccountKey)
        try {
            val token = sessionToken(account, requestGeneration, authorize)
            if (requestGeneration != generation) return@withContext
            selectionMutex.withLock {
                if (requestGeneration == generation) withContext(Dispatchers.IO) {
                    selectionStore.write(account.name)
                }
            }
            if (requestGeneration != generation) return@withContext
            mutableAccountState.value = StreamingAccountState(connected = true, loading = true, accountKey = sha256(account.name))
            try { favoriteSyncScheduler?.schedule(sha256(account.name)) } catch (_: Exception) { }
            readLibrary(account, token, requestGeneration, more = false, authorize = authorize)
        } catch (e: CancellationException) {
            cancelRequest(requestGeneration, clearLibraryLoading = true)
            throw e
        } catch (e: Exception) {
            if (requestGeneration == generation) {
                selectedAccount = null
                accessToken = null
                mutableAccountState.value = StreamingAccountState(failure = failureOf(e), accountKey = knownAccountKey)
            }
        }
    }

    suspend fun refreshLibrary(more: Boolean = false, authorize: suspend (Intent) -> Unit) =
        withContext(Dispatchers.Main.immediate) {
            val account = selectedAccount ?: return@withContext
            val previous = mutableAccountState.value
            if (!previous.connected || previous.loading || (more && previous.nextPageToken == null)) {
                return@withContext
            }
            val requestGeneration = generation
            mutableAccountState.value = previous.copy(loading = true, failure = null)
            try {
                // The provider refreshes tokens that are expired or close to expiration.
                val token = sessionToken(account, requestGeneration, authorize)
                if (requestGeneration != generation) return@withContext
                readLibrary(account, token, requestGeneration, more, authorize)
            } catch (e: CancellationException) {
                cancelRequest(requestGeneration, clearLibraryLoading = true)
                throw e
            } catch (e: Exception) {
                if (requestGeneration == generation) {
                    publishRequestFailure(failureOf(e))
                }
            }
        }

    suspend fun openPlaylist(playlist: AccountPlaylist, authorize: suspend (Intent) -> Unit) =
        withContext(Dispatchers.Main.immediate) {
            if (!mutableAccountState.value.connected) return@withContext
            ++playlistGeneration
            playlistPageHistory.clear()
            failedPlaylistRequest = null
            mutableAccountState.value = mutableAccountState.value.copy(selectedPlaylist = playlist,
                tracks = emptyList(), tracksLoading = false, tracksNextPageToken = null,
                tracksPageToken = null, tracksHasPrevious = false, trackFailure = null)
            readPlaylist(more = false, authorize = authorize)
        }

    suspend fun loadPlaylistMore(authorize: suspend (Intent) -> Unit) = withContext(Dispatchers.Main.immediate) {
        if (mutableAccountState.value.tracksNextPageToken != null) readPlaylist(more = true, authorize = authorize)
    }

    suspend fun loadPlaylistPrevious(authorize: suspend (Intent) -> Unit) = withContext(Dispatchers.Main.immediate) {
        if (playlistPageHistory.isNotEmpty()) readPlaylist(more = false, previousPage = true, authorize = authorize)
    }

    suspend fun retryPlaylistPage(authorize: suspend (Intent) -> Unit) = withContext(Dispatchers.Main.immediate) {
        val request = failedPlaylistRequest ?: return@withContext
        readPlaylist(more = request.more, previousPage = request.previous, authorize = authorize, retry = request)
    }

    suspend fun closePlaylist() = withContext(Dispatchers.Main.immediate) {
        ++playlistGeneration
        playlistPageHistory.clear()
        failedPlaylistRequest = null
        mutableAccountState.value = mutableAccountState.value.copy(selectedPlaylist = null,
            tracks = emptyList(), tracksLoading = false, tracksNextPageToken = null,
            tracksPageToken = null, tracksHasPrevious = false, trackFailure = null)
    }

    fun queueFeedAfterTrack(playlistId: String, videoId: String, sourceIndex: Int? = null): StreamingQueueFeed? {
        val state = mutableAccountState.value
        if (!state.connected || state.selectedPlaylist?.id != playlistId) return null
        val index = sourceIndex?.takeIf { state.tracks.getOrNull(it)?.id == videoId }
            ?: if (sourceIndex == null) state.tracks.indexOfFirst { it.id == videoId } else -1
        if (index < 0) return null
        return if (index < state.tracks.lastIndex) StreamingQueueFeed(
            playlistId, StreamingQueueFeedSource.ACCOUNT, nextPageToken = state.tracksPageToken,
            accountKey = selectedAccountKey, pageOffset = index + 1
        ) else state.tracksNextPageToken?.let { cursor -> StreamingQueueFeed(
            playlistId, StreamingQueueFeedSource.ACCOUNT, nextPageToken = cursor, accountKey = selectedAccountKey
        ) }
    }

    /** Playback can advance a remote queue without changing the collection being browsed. */
    suspend fun playlistTracksPage(playlistId: String, nextPageToken: String?): AccountPlaylistTracksPage =
        withContext(Dispatchers.Main.immediate) {
            val account = selectedAccount ?: throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
            val token = accessToken ?: throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
            val requestGeneration = generation
            val page = try {
                authorized(account, token, requestGeneration, authorize = {
                    throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
                }) { library.playlistTracks(it, playlistId, nextPageToken) }
            } catch (cancelled: CancellationException) {
                cancelRequest(requestGeneration)
                throw cancelled
            } catch (failure: AccountAccessException) {
                if (requestGeneration == generation && accountFailureEndsSession(failure.failure, hasToken = hasAccountSession)) {
                    publishRequestFailure(failure.failure)
                }
                throw failure
            }
            if (requestGeneration != generation) throw CancellationException()
            if (page.truncated || (nextPageToken != null && nextPageToken == page.nextPageToken)) {
                throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            }
            page
        }

    suspend fun cancelImport() = withContext(Dispatchers.Main.immediate) {
        importJob?.cancel()
        mutableAccountState.value = mutableAccountState.value.copy(
            importProgress = mutableAccountState.value.importProgress?.copy(running = false))
    }

    private suspend fun readPlaylist(more: Boolean, previousPage: Boolean = false, authorize: suspend (Intent) -> Unit,
        retry: PlaylistPageRequest? = null) {
        val previous = mutableAccountState.value
        if (!previous.connected || previous.tracksLoading) return
        val playlist = previous.selectedPlaylist ?: return
        val account = selectedAccount ?: return
        val token = accessToken ?: run {
            publishRequestFailure(AccountFailure.SESSION_EXPIRED)
            return
        }
        val requestGeneration = generation
        val requestPlaylistGeneration = playlistGeneration
        var cursor = if (retry != null) retry.cursor else when {
            previousPage -> playlistPageHistory.lastOrNull()
            more -> previous.tracksNextPageToken
            else -> null
        }
        val request = PlaylistPageRequest(more, previousPage, cursor)
        mutableAccountState.value = previous.copy(tracksLoading = true, trackFailure = null)
        try {
            var page = authorized(account, token, requestGeneration, authorize) {
                library.playlistTracks(it, playlist.id, cursor)
            }
            val seen = hashSetOf<String?>(cursor)
            var emptyPages = 1
            while (page.tracks.isEmpty() && page.nextPageToken != null && emptyPages++ < 5) {
                val next = page.nextPageToken
                if (!seen.add(next)) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
                cursor = next
                page = authorized(account, token, requestGeneration, authorize) {
                    library.playlistTracks(it, playlist.id, cursor)
                }
            }
            if (requestGeneration != generation || requestPlaylistGeneration != playlistGeneration) return
            if (page.truncated || (more && page.nextPageToken == previous.tracksNextPageToken)) {
                throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            }
            if (previousPage) playlistPageHistory.removeAt(playlistPageHistory.lastIndex)
            else if (more) playlistPageHistory.add(previous.tracksPageToken)
            failedPlaylistRequest = null
            mutableAccountState.value = mutableAccountState.value.copy(tracks = page.tracks,
                tracksLoading = false, tracksNextPageToken = page.nextPageToken,
                tracksPageToken = cursor, tracksHasPrevious = playlistPageHistory.isNotEmpty(), trackFailure = null)
        } catch (cancelled: CancellationException) {
            if (requestGeneration == generation && requestPlaylistGeneration == playlistGeneration) {
                failedPlaylistRequest = request.copy(cursor = cursor)
                cancelRequest(requestGeneration)
                mutableAccountState.value = mutableAccountState.value.copy(tracksLoading = false)
            }
            throw cancelled
        } catch (failure: Exception) {
            if (requestGeneration == generation && requestPlaylistGeneration == playlistGeneration) {
                failedPlaylistRequest = request.copy(cursor = cursor)
                if (accountFailureEndsSession(failureOf(failure), hasToken = hasAccountSession)) {
                    publishRequestFailure(failureOf(failure))
                }
                mutableAccountState.value = mutableAccountState.value.copy(tracksLoading = false, trackFailure = failureOf(failure))
            }
        }
    }

    /** Each page is committed locally with its cursor; cancellation/retry resumes the next page. */
    suspend fun importPlaylist(playlist: AccountPlaylist, localLibrary: StreamingLibraryRepository,
        authorize: suspend (Intent) -> Unit, restart: Boolean = false): StreamingPlaylist? = withContext(Dispatchers.Main.immediate) {
            val account = selectedAccount ?: return@withContext null
            if (!mutableAccountState.value.connected || mutableAccountState.value.importProgress?.running == true) return@withContext null
            val requestGeneration = generation
            var saved: StreamingPlaylist? = null
            importJob = currentCoroutineContext()[Job]
            mutableAccountState.value = mutableAccountState.value.copy(importProgress = AccountImportProgress(playlist.id, running = true))
            try {
                val token = sessionToken(account, requestGeneration, authorize)
                if (requestGeneration != generation) return@withContext null
                val accountKey = sha256(account.name)
                val name = if (playlist.kind == AccountPlaylistKind.LIKED_MUSIC) appContext.getString(R.string.account_liked_music) else playlist.title
                var imported = localLibrary.beginRemoteImport(name, playlist.id, accountKey, restart)
                saved = imported
                val cursors = HashSet<String>()
                while (imported.remoteImport?.complete != true) {
                    currentCoroutineContext().ensureActive()
                    if (requestGeneration != generation) throw CancellationException()
                    val cursor = imported.remoteImport?.nextPageToken
                    if (cursor != null && !cursors.add(sha256(cursor))) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
                    val page = authorized(account, accessToken ?: token, requestGeneration, authorize) {
                        library.playlistTracks(it, playlist.id, cursor)
                    }
                    if (requestGeneration != generation) throw CancellationException()
                    if (page.truncated || (cursor != null && cursor == page.nextPageToken)) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
                    if (playlist.kind == AccountPlaylistKind.LIKED_MUSIC) {
                        localLibrary.mergeYouTubeFavorites(page.tracks, accountKey)
                    }
                    imported = localLibrary.appendRemoteImportPage(imported.id, page.tracks, page.nextPageToken)
                    saved = imported
                    currentCoroutineContext().ensureActive()
                    if (requestGeneration != generation) throw CancellationException()
                    mutableAccountState.value = mutableAccountState.value.copy(importProgress = AccountImportProgress(
                        playlist.id, imported.id, imported.trackCount, imported.remoteImport?.pageTrackCounts?.size ?: 0,
                        running = imported.remoteImport?.complete != true, complete = imported.remoteImport?.complete == true
                    ))
                }
                if (requestGeneration != generation) return@withContext null
                mutableAccountState.value = mutableAccountState.value.copy(importProgress = AccountImportProgress(
                    playlist.id, imported.id, imported.trackCount, imported.remoteImport?.pageTrackCounts?.size ?: 0, complete = true
                ))
                imported
            } catch (e: CancellationException) {
                if (requestGeneration == generation) {
                    cancelRequest(requestGeneration)
                    mutableAccountState.value = mutableAccountState.value.copy(
                        importProgress = mutableAccountState.value.importProgress?.copy(running = false))
                }
                throw e
            } catch (e: Exception) {
                saved?.id?.let { id ->
                    try { localLibrary.markRemoteImportFailed(id) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Keep previously committed pages even if storage is full. */ }
                }
                if (requestGeneration == generation) {
                    if (accountFailureEndsSession(failureOf(e), hasToken = hasAccountSession)) publishRequestFailure(failureOf(e))
                    mutableAccountState.value = mutableAccountState.value.copy(importProgress = AccountImportProgress(
                        playlist.id, saved?.id, saved?.trackCount ?: 0,
                        saved?.remoteImport?.pageTrackCounts?.size ?: 0, failure = failureOf(e)))
                }
                saved
            } finally {
                if (importJob === currentCoroutineContext()[Job]) importJob = null
            }
        }

    suspend fun disconnect() = withContext(Dispatchers.Main.immediate) {
        val disconnectGeneration = ++generation
        importJob?.cancel()
        val token = accessToken
        selectedAccountKey?.let { try { favoriteSyncScheduler?.cancel(it) } catch (_: Exception) { } }
        accessToken = null
        selectedAccount = null
        mutableAccountState.value = StreamingAccountState()
        ++playlistGeneration
        playlistPageHistory.clear()
        failedPlaylistRequest = null
        // Reserve the write in session order before dispatching IO. Closing this dialog or a
        // failed reconnect must not bring the explicitly forgotten account back on next launch.
        withContext(NonCancellable) {
            selectionMutex.withLock { withContext(Dispatchers.IO) { selectionStore.clear() } }
        }
        if (token != null) {
            // Disconnect this application's scoped token; do not remove the provider's account.
            tokenRefreshMutex.withLock {
                if (disconnectGeneration == generation) {
                    try { invalidateToken(token) } catch (_: AccountAccessException) { }
                }
            }
        }
    }

    private suspend fun readLibrary(
        account: Account,
        initialToken: String,
        requestGeneration: Long,
        more: Boolean,
        authorize: suspend (Intent) -> Unit
    ) {
        val previous = mutableAccountState.value
        val pageToken = if (more) previous.nextPageToken else null
        if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_read_begin")
        try {
            val page = authorized(account, initialToken, requestGeneration, authorize) {
                library.playlists(it, pageToken)
            }
            if (requestGeneration != generation) return
            val likedMusic = AccountPlaylist("LM", "", null, kind = AccountPlaylistKind.LIKED_MUSIC)
            val playlists = (if (more) previous.playlists + page.playlists else listOf(likedMusic) + page.playlists)
                .distinctBy { it.id }
            if (more && page.nextPageToken == pageToken && pageToken != null) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            mutableAccountState.value = mutableAccountState.value.copy(
                connected = true,
                loading = false,
                failure = null,
                playlists = playlists,
                libraryLoaded = true,
                nextPageToken = page.nextPageToken
            )
            if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_loaded")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (requestGeneration == generation) {
                if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_read_failed:${failureOf(e)}:${accountLibraryExceptionKind(e)}")
                publishRequestFailure(failureOf(e))
            }
        }
    }

    private suspend fun <T> authorized(
        account: Account,
        token: String,
        requestGeneration: Long,
        authorize: suspend (Intent) -> Unit,
        request: suspend (String) -> T
    ): T = try {
        request(token)
    } catch (e: AccountAccessException) {
        if (e.failure != AccountFailure.SESSION_EXPIRED) throw e
        if (requestGeneration != generation) throw CancellationException()
        val refreshedToken = sessionToken(account, requestGeneration, authorize, rejectedToken = token)
        request(refreshedToken)
    }

    private suspend fun sessionToken(
        account: Account,
        requestGeneration: Long,
        authorize: suspend (Intent) -> Unit,
        rejectedToken: String? = null
    ): String {
        val operation = TokenOperation(requestGeneration)
        try {
            return acquireAccountToken(
                mutex = tokenRefreshMutex,
                currentToken = { accessToken },
                ensureSession = {
                    if (requestGeneration != generation || selectedAccount != account) throw CancellationException()
                    // This callback runs only after acquiring the provider mutex. A cancelled
                    // waiter never becomes the owner of another request's renewal.
                    tokenOperation = operation
                },
                publishToken = { accessToken = it },
                request = { requestToken(account, authorize) },
                invalidate = ::invalidateToken,
                rejectedToken = rejectedToken
            )
        } finally {
            if (tokenOperation === operation) tokenOperation = null
        }
    }

    private fun cancelRequest(requestGeneration: Long, clearLibraryLoading: Boolean = false) {
        if (requestGeneration != generation) return
        // Clear the cancelled screen's spinner while a same-session request finishes renewal.
        // A provider operation from an older account must not keep a cancelled login alive.
        if (tokenOperation?.generation == requestGeneration) {
            if (clearLibraryLoading) mutableAccountState.value = mutableAccountState.value.copy(loading = false)
            return
        }
        if (accessToken == null) {
            ++generation
            selectedAccount = null
            mutableAccountState.value = StreamingAccountState(failure = AccountFailure.CANCELLED,
                accountKey = mutableAccountState.value.accountKey)
        } else if (clearLibraryLoading) {
            mutableAccountState.value = mutableAccountState.value.copy(loading = false)
        }
    }

    private fun publishRequestFailure(failure: AccountFailure) {
        // A concurrent read can fail while renewal has temporarily cleared the old token.
        // Keep that renewal alive for transient errors from the unrelated request.
        if (accountFailureEndsSession(failure, hasToken = hasAccountSession)) {
            accessToken = null
            selectedAccount = null
            ++generation
            mutableAccountState.value = StreamingAccountState(failure = failure,
                accountKey = mutableAccountState.value.accountKey)
        } else {
            mutableAccountState.value = mutableAccountState.value.copy(loading = false, failure = failure)
        }
    }

    private suspend fun requestToken(account: Account, authorize: suspend (Intent) -> Unit): String {
        // The native authenticator's legacy OAuth path can return null after an error and leave
        // AccountManager waiting forever. Use GmsCore's foreground API when its service exists.
        val modern = tokenClient.isSupported()
        if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", if (modern) "modern_start" else "native_start")
        try {
            return requestAccountToken(
                request = {
                    if (modern) tokenClient.request(account, YOUTUBE_SCOPE)
                    else requestTokenResponse(account)
                },
                authorize = authorize,
                authorizationKey = { it.component?.flattenToString().orEmpty() }
            )
        } catch (e: AccountAccessException) {
            if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "request_failed:${e.failure.name}")
            throw e
        }
    }

    private suspend fun invalidateToken(token: String) {
        if (tokenClient.isSupported()) tokenClient.invalidate(token)
        else withContext(Dispatchers.IO) {
            try { accountManager.invalidateAuthToken(ACCOUNT_TYPE, token) }
            catch (_: SecurityException) { throw AccountAccessException(AccountFailure.PROVIDER) }
        }
    }

    private suspend fun requestTokenResponse(account: Account): AccountTokenResponse<Intent> =
        suspendCancellableCoroutine { continuation ->
            try {
                // GmsCore carries these options into AskPermissionActivity. Its consent retry must
                // retain the AccountManager caller contract used by the initial token request.
                val options = Bundle().apply { putBoolean(FROM_ACCOUNT_MANAGER, true) }
                val request = accountManager.getAuthToken(
                    account, YOUTUBE_SCOPE, options, false,
                    { future ->
                        try {
                            val result = future.result
                            val returnedName = result.getString(AccountManager.KEY_ACCOUNT_NAME)
                            val returnedType = result.getString(AccountManager.KEY_ACCOUNT_TYPE)
                            if ((returnedName != null && returnedName != account.name) ||
                                (returnedType != null && returnedType != ACCOUNT_TYPE)) {
                                throw AccountAccessException(AccountFailure.PROVIDER)
                            }
                            val token = result.getString(AccountManager.KEY_AUTHTOKEN)
                            val authorization = BundleCompat.getParcelable(
                                result, AccountManager.KEY_INTENT, Intent::class.java
                            )?.let { prepareLegacyAuthorization(it, account) }
                            if (token == null && authorization == null) {
                                throw AccountAccessException(AccountFailure.PROVIDER)
                            }
                            if (continuation.isActive) continuation.resume(AccountTokenResponse(token, authorization))
                        } catch (e: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(
                                AccountAccessException(failureOf(e))
                            )
                        }
                    }, null
                )
                continuation.invokeOnCancellation { request.cancel(true) }
            } catch (e: Exception) {
                if (continuation.isActive) continuation.resumeWithException(AccountAccessException(failureOf(e)))
            }
        }

    private fun prepareLegacyAuthorization(intent: Intent, account: Account): Intent {
        val target = accountConsentTarget(intent.component?.packageName, intent.component?.className, PACKAGE_NAME)
        val expected = AccountConsentIdentity(account.name, account.type, YOUTUBE_SCOPE)
        val prepared = Intent(intent)
        when (target) {
            AccountConsentTarget.ANDROID_PERMISSION -> {
                val extras = intent.extras ?: throw AccountAccessException(AccountFailure.PROVIDER)
                val requested = BundleCompat.getParcelable(extras, "account", Account::class.java)
                requireAccountConsentIdentity(AccountConsentIdentity(requested?.name, requested?.type,
                    extras.getString("authTokenType")), expected)
                if (extras.getInt("uid", -1) != Process.myUid()) throw AccountAccessException(AccountFailure.PROVIDER)
                // AccountManager's notification-oriented intent defaults to a new task, which
                // immediately cancels ActivityResult tracking even while its consent stays open.
                prepared.flags = prepared.flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
            }
            AccountConsentTarget.PROVIDER_PERMISSION -> {
                requireAccountConsentIdentity(AccountConsentIdentity(
                    intent.getStringExtra(AccountManager.KEY_ACCOUNT_NAME),
                    intent.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE),
                    intent.getStringExtra(AccountManager.KEY_AUTHTOKEN)), expected)
                // Legacy GmsCore incorrectly substitutes its compatibility package in this UI
                // intent. Consent must verify our real package against our real UID and PID.
                prepared.putExtra(AccountManager.KEY_ANDROID_PACKAGE_NAME, appContext.packageName)
                prepared.putExtra(AccountManager.KEY_CALLER_UID, Process.myUid())
                prepared.putExtra(AccountManager.KEY_CALLER_PID, Process.myPid())
                prepared.putExtra(FROM_ACCOUNT_MANAGER, true)
            }
            AccountConsentTarget.PROVIDER_RECOVERY -> Unit
        }
        return prepared
    }

    private fun failureOf(error: Exception): AccountFailure = when (error) {
        is AccountAccessException -> error.failure
        is OperationCanceledException -> AccountFailure.CANCELLED
        is IOException -> AccountFailure.NETWORK
        is AuthenticatorException, is SecurityException -> AccountFailure.PROVIDER
        else -> AccountFailure.PROVIDER
    }

    suspend fun inspect(): GmsCoreInstallation = withContext(Dispatchers.IO) {
        try {
            @Suppress("DEPRECATION")
            val info = appContext.packageManager.getPackageInfo(PACKAGE_NAME, 0)
            val app = info.applicationInfo
            val enabled = app?.enabled == true &&
                (app.flags and ApplicationInfo.FLAG_SUSPENDED) == 0
            val authenticatorAvailable = enabled &&
                AccountManager.get(appContext).authenticatorTypes.any {
                    it.type == ACCOUNT_TYPE && it.packageName == PACKAGE_NAME
                }
            GmsCoreInstallation(
                state = when {
                    !enabled -> GmsCoreState.DISABLED
                    authenticatorAvailable -> GmsCoreState.READY
                    else -> GmsCoreState.AUTHENTICATOR_UNAVAILABLE
                },
                version = info.versionName
            )
        } catch (_: PackageManager.NameNotFoundException) {
            GmsCoreInstallation(GmsCoreState.NOT_INSTALLED)
        } catch (_: SecurityException) {
            GmsCoreInstallation(GmsCoreState.UNAVAILABLE)
        }
    }

    companion object {
        const val PACKAGE_NAME = "app.revanced.android.gms"
        const val ACCOUNT_TYPE = "app.revanced"
        const val RELEASES_URL = "https://github.com/ReVanced/GmsCore/releases"
        // GmsCore's YouTube Music compatibility client uses YouTube account permission for
        // library browsing and the explicit favorite changes requested by the user.
        private const val YOUTUBE_SCOPE = "oauth2:https://www.googleapis.com/auth/youtube"
        private const val FROM_ACCOUNT_MANAGER = "from_account_manager"
        private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** The system selects only the ReVanced authenticator; no account result is read by Retro. */
        fun addAccountIntent(): Intent = Intent(Settings.ACTION_ADD_ACCOUNT).apply {
            putExtra(Settings.EXTRA_ACCOUNT_TYPES, arrayOf(ACCOUNT_TYPE))
        }

        /** Public, exported entry point from the upstream ReVanced GmsCore manifest. */
        fun settingsIntent(): Intent = Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(PACKAGE_NAME, "org.microg.gms.ui.MainSettingsActivity")
        }

        fun appDetailsIntent(): Intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:$PACKAGE_NAME".toUri()
        )

        fun releasesIntent(): Intent = Intent(Intent.ACTION_VIEW, RELEASES_URL.toUri())

        fun youtubeMusicIntent(): Intent = Intent(
            Intent.ACTION_VIEW,
            "https://music.youtube.com/".toUri()
        )
    }
}

private fun AccountFailure.toFavoriteFailure(): StreamingFavoriteSyncFailure = when (this) {
    AccountFailure.CANCELLED, AccountFailure.SESSION_EXPIRED -> StreamingFavoriteSyncFailure.SESSION_EXPIRED
    AccountFailure.PROVIDER -> StreamingFavoriteSyncFailure.PROVIDER
    AccountFailure.NETWORK -> StreamingFavoriteSyncFailure.NETWORK
    AccountFailure.TIMEOUT -> StreamingFavoriteSyncFailure.TIMEOUT
    AccountFailure.ACCESS_DENIED -> StreamingFavoriteSyncFailure.ACCESS_DENIED
    AccountFailure.INVALID_RESPONSE -> StreamingFavoriteSyncFailure.INVALID_RESPONSE
}

enum class GmsCoreState { NOT_INSTALLED, DISABLED, READY, AUTHENTICATOR_UNAVAILABLE, UNAVAILABLE }

data class GmsCoreInstallation(val state: GmsCoreState, val version: String? = null)

data class StreamingAccountState(
    val connected: Boolean = false,
    val loading: Boolean = false,
    val playlists: List<AccountPlaylist> = emptyList(),
    val libraryLoaded: Boolean = false,
    val nextPageToken: String? = null,
    val failure: AccountFailure? = null,
    val selectedPlaylist: AccountPlaylist? = null,
    val tracks: List<StreamingTrack> = emptyList(),
    val tracksLoading: Boolean = false,
    val tracksNextPageToken: String? = null,
    val trackFailure: AccountFailure? = null,
    val importProgress: AccountImportProgress? = null,
    val accountKey: String? = null,
    val tracksPageToken: String? = null,
    val tracksHasPrevious: Boolean = false
)
