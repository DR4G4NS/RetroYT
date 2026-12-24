package code.name.monkey.retromusic.streaming

import android.content.Intent
import android.os.Parcelable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import code.name.monkey.retromusic.streaming.account.AccountPlaylist
import code.name.monkey.retromusic.streaming.account.GmsCoreCompanion
import code.name.monkey.retromusic.streaming.account.StreamingAccountState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.supervisorScope
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class StreamingSearchPhase { IDLE, LOADING, RESULTS, EMPTY, ERROR }

data class StreamingSearchState(
    val query: String = "",
    val tracks: List<StreamingTrack> = emptyList(),
    val phase: StreamingSearchPhase = StreamingSearchPhase.IDLE,
    val failure: StreamingFailure? = null,
    val nextPageToken: String? = null,
    val loadingMore: Boolean = false,
    val pageFailure: StreamingFailure? = null,
    val videoOnly: Boolean = false,
    val refreshCursorOnRetry: Boolean = false
)

data class StreamingHomeState(
    val query: String = "",
    val tracks: List<StreamingTrack> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val failure: StreamingFailure? = null,
    val videoTracks: List<StreamingTrack> = emptyList(),
    val albums: List<StreamingAlbum> = emptyList(),
    val quickPicks: List<StreamingTrack> = emptyList(),
    val forgottenFavorites: List<StreamingTrack> = emptyList(),
    val videoFailure: StreamingFailure? = null,
    val albumFailure: StreamingFailure? = null,
    val personalized: Boolean = false
)

data class StreamingPlaylistViewState(
    val id: String? = null,
    val tracks: List<StreamingTrack> = emptyList(),
    val offset: Int = 0,
    val previousOffset: Int? = null,
    val nextOffset: Int? = null,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val failedOffset: Int? = null
)

/** Contains an account-provider authorization screen, never account credentials. */
data class StreamingAccountAuthorization(val id: Long, val intent: Intent)

/** Owns catalogue and account browsing across rotation without retaining a Fragment. */
class StreamingViewModel(
    private val repository: StreamingRepository,
    private val accountProvider: GmsCoreCompanion? = null,
    private val localLibrary: StreamingLibraryRepository? = null,
    private val personalHome: suspend () -> List<StreamingTrack> = {
        accountProvider?.homeRecommendations().orEmpty()
    }
) : ViewModel() {
    var showingLibrary: Boolean = false
    var showingHome: Boolean = true
    var collection: String = "recent"
    var searchScrollState: Parcelable? = null
    private val mutableState = MutableStateFlow(StreamingSearchState())
    val state = mutableState.asStateFlow()
    private val mutableHome = MutableStateFlow(StreamingHomeState())
    private val homeVisible = MutableStateFlow(false)
    private val homeLibrary = localLibrary?.state?.map { snapshot ->
        // Position checkpoints and playlist writes do not change recommendation shelves.
        StreamingLibrarySnapshot(favorites = snapshot.favorites, recentlyPlayed = snapshot.recentlyPlayed)
    }?.distinctUntilChanged()
    val home = homeLibrary?.let { library ->
        combine(mutableHome, library) { catalogue, snapshot ->
            withContext(Dispatchers.Default) {
                val shelves = StreamingHomeRecommendations.from(snapshot, catalogue.tracks)
                catalogue.copy(quickPicks = shelves.quickPicks, forgottenFavorites = shelves.forgottenFavorites)
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, StreamingHomeState())
    } ?: mutableHome.asStateFlow()
    private val mutablePlaylist = MutableStateFlow(StreamingPlaylistViewState())
    val playlist = mutablePlaylist.asStateFlow()
    private val mutableAlbum = MutableStateFlow(StreamingAlbumViewState())
    val album = mutableAlbum.asStateFlow()
    private var albumJob: Job? = null
    private var albumGeneration = 0L
    val accountState = accountProvider?.accountState ?: MutableStateFlow(StreamingAccountState()).asStateFlow()
    private val mutableAuthorization = MutableStateFlow<StreamingAccountAuthorization?>(null)
    val authorization = mutableAuthorization.asStateFlow()
    private var authorizationId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
    private var pendingAuthorization: CompletableDeferred<Unit>? = null
    private var searchJob: Job? = null
    private var homeJob: Job? = null
    private var homeGeneration = 0L
    private var homeRevision = 0
    private var homeQueries: StreamingHomeQueries? = null
    private var homeListeningKey: Pair<String?, List<String>>? = null
    private var favoriteSyncJob: Job? = null
    private var accountJob: Job? = null
    private var accountNavigationJob: Job? = null
    private val authorizationMutex = Mutex()
    private var playlistJob: Job? = null
    private var playlistVersion = 0L
    private var generation = 0L

    init {
        homeLibrary?.let { library ->
            viewModelScope.launch {
                combine(library, homeVisible) { _, visible -> visible }.collectLatest { visible ->
                    if (!visible) return@collectLatest
                    // Collapse library hydration and rapid track skips into one refresh.
                    delay(750)
                    mutableHome.value.query.takeIf(String::isNotBlank)?.let { loadHome(it) }
                }
            }
        }
        accountProvider?.let { provider ->
            viewModelScope.launch {
                var previous = provider.accountState.value.let { if (it.connected) it.accountKey else null }
                provider.accountState.map { if (it.connected) it.accountKey else null }
                    .distinctUntilChanged().collect { accountKey ->
                        if (accountKey != previous) {
                            previous = accountKey
                            val query = mutableHome.value.query
                            homeJob?.cancel()
                            homeGeneration++
                            homeQueries = null
                            // Never keep another account's recommendations on screen after switching.
                            mutableHome.value = StreamingHomeState(query = query)
                            if (query.isNotBlank() && homeVisible.value) loadHome(query)
                        }
                    }
            }
        }
    }

    fun setHomeVisible(visible: Boolean) {
        if (homeVisible.value && !visible && homeJob?.isActive == true) {
            homeJob?.cancel()
            homeGeneration++
            homeQueries = null
            mutableHome.value = mutableHome.value.copy(loading = false)
        }
        homeVisible.value = visible
    }

    fun search(query: String, immediate: Boolean = false, force: Boolean = false) {
        val normalized = StreamingSearchQuery.normalize(query)
        if (!force && normalized == state.value.query &&
            (!immediate || state.value.phase != StreamingSearchPhase.LOADING)
        ) return

        searchJob?.cancel()
        val requestGeneration = ++generation
        val videoOnly = state.value.videoOnly
        searchScrollState = null
        if (normalized.isEmpty()) {
            mutableState.value = StreamingSearchState(videoOnly = videoOnly)
            return
        }
        mutableState.value = StreamingSearchState(query = normalized, phase = StreamingSearchPhase.LOADING,
            videoOnly = videoOnly)
        searchJob = viewModelScope.launch {
            if (!immediate) delay(350)
            try {
                val result = searchNonEmptyPage(normalized, null, videoOnly)
                val page = result.page
                ensureActive()
                if (requestGeneration != generation) return@launch
                mutableState.value = StreamingSearchState(
                    query = normalized,
                    tracks = page.tracks.take(MAX_RESULTS),
                    phase = if (page.tracks.isEmpty()) StreamingSearchPhase.EMPTY else StreamingSearchPhase.RESULTS,
                    nextPageToken = page.nextPageToken.takeIf { page.tracks.size < MAX_RESULTS },
                    pageFailure = result.failure, videoOnly = videoOnly
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                if (requestGeneration != generation) return@launch
                mutableState.value = StreamingSearchState(
                    query = normalized,
                    phase = StreamingSearchPhase.ERROR,
                    failure = failureOf(exception), videoOnly = videoOnly
                )
            }
        }
    }

    fun setSearchVideos(videoOnly: Boolean) {
        if (state.value.videoOnly == videoOnly) return
        mutableState.value = state.value.copy(videoOnly = videoOnly)
        search(state.value.query, immediate = true, force = true)
    }

    private data class SearchPageResult(val page: StreamingSearchResultsPage, val failure: StreamingFailure? = null)

    /** Empty provider pages can still have useful continuations. Bound work per tap and
     * retain the exact failed cursor so Retry never skips an unseen page. */
    private suspend fun searchNonEmptyPage(query: String, token: String?, videoOnly: Boolean): SearchPageResult {
        var cursor = token
        val seen = HashSet<String>()
        repeat(MAX_EMPTY_PAGES) {
            val requested = cursor
            if (requested != null && !seen.add(requested)) {
                return SearchPageResult(StreamingSearchResultsPage(emptyList()))
            }
            val page = try {
                if (videoOnly) repository.searchVideoPage(query, requested) else repository.searchPage(query, requested)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (expired: StreamingSearchPageExpiredException) {
                throw expired
            } catch (exception: Exception) {
                if (requested == null) throw exception
                return SearchPageResult(StreamingSearchResultsPage(emptyList(), requested), failureOf(exception))
            }
            cursor = page.nextPageToken?.takeUnless { it in seen }
            if (page.tracks.isNotEmpty() || cursor == null) return SearchPageResult(page.copy(nextPageToken = cursor))
        }
        return SearchPageResult(StreamingSearchResultsPage(emptyList(), cursor))
    }

    fun loadMore() {
        val previous = state.value
        val token = previous.nextPageToken ?: return
        if (previous.loadingMore || previous.phase !in listOf(StreamingSearchPhase.RESULTS, StreamingSearchPhase.EMPTY)) return
        val requestGeneration = generation
        mutableState.value = previous.copy(loadingMore = true, pageFailure = null)
        searchJob = viewModelScope.launch {
            try {
                val result = if (previous.refreshCursorOnRetry) {
                    repository.invalidateSearch(previous.query)
                    searchNonEmptyPage(previous.query, null, previous.videoOnly)
                } else try {
                    searchNonEmptyPage(previous.query, token, previous.videoOnly)
                } catch (_: StreamingSearchPageExpiredException) {
                    ensureActive()
                    if (requestGeneration != generation) return@launch
                    repository.invalidateSearch(previous.query)
                    // Refresh only the provider cursor. Existing rows and scroll remain valid.
                    mutableState.value = mutableState.value.copy(refreshCursorOnRetry = true)
                    searchNonEmptyPage(previous.query, null, previous.videoOnly)
                }
                val page = result.page
                val tracks = withContext(Dispatchers.Default) {
                    (previous.tracks + page.tracks).distinctBy { it.id }.take(MAX_RESULTS)
                }
                ensureActive()
                if (requestGeneration != generation) return@launch
                mutableState.value = previous.copy(
                    tracks = tracks,
                    phase = if (tracks.isEmpty()) StreamingSearchPhase.EMPTY else StreamingSearchPhase.RESULTS,
                    nextPageToken = page.nextPageToken.takeIf {
                        (it != token || result.failure != null) && tracks.size < MAX_RESULTS
                    },
                    loadingMore = false,
                    pageFailure = result.failure, refreshCursorOnRetry = false
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                if (requestGeneration != generation) return@launch
                mutableState.value = previous.copy(loadingMore = false, pageFailure = failureOf(exception),
                    refreshCursorOnRetry = mutableState.value.refreshCursorOnRetry ||
                        exception is StreamingSearchPageExpiredException)
            }
        }
    }

    fun loadHome(query: String, force: Boolean = false) {
        val normalized = StreamingSearchQuery.normalize(query)
        if (normalized.isBlank()) return
        if (force) retryPendingFavorites()
        if (force) homeRevision += 1
        val snapshot = localLibrary?.state?.value ?: StreamingLibrarySnapshot()
        val listeningKey = snapshot.recentlyPlayed.firstOrNull()?.track?.id to snapshot.favorites.map { it.id }
        val plan = StreamingHomeQueries.from(snapshot, normalized, homeRevision)
        if (!force && mutableHome.value.query == normalized && homeQueries == plan &&
            homeListeningKey == listeningKey &&
            (mutableHome.value.loaded || mutableHome.value.loading)) return
        homeJob?.cancel()
        val requestGeneration = ++homeGeneration
        val previousQueries = homeQueries
        val previousHome = mutableHome.value
        val reuseShelves = !force && previousQueries?.copy(radioSeeds = plan.radioSeeds) == plan && previousHome.loaded
        homeQueries = plan
        homeListeningKey = listeningKey
        mutableHome.value = mutableHome.value.copy(query = normalized, loading = true,
            failure = null, videoFailure = null, albumFailure = null)
        homeJob = viewModelScope.launch {
            if (force) withContext(Dispatchers.IO) {
                // A UI retry must reach the provider, including cached empty and failed shelves.
                listOfNotNull(previousQueries, plan).flatMap {
                    it.discoveryQueries + listOfNotNull(it.videos, it.albums, it.fallbackDiscoveryQuery)
                }
                    .distinct().forEach(repository::invalidateSearch)
            }
            supervisorScope {
                var personalTracks: List<StreamingTrack> = emptyList()
                var radioTracks: List<StreamingTrack> = emptyList()
                var publicTracks: List<StreamingTrack>? = null
                val recentIds = snapshot.recentlyPlayed.sortedByDescending { it.lastPlayedAtMs }
                    .take(20).mapTo(HashSet()) { it.track.id }
                fun discoveryMix() = streamingHomeDiscoveryMix(
                    personalTracks, radioTracks, publicTracks.orEmpty(), recentIds)
                launch {
                    val tracks = try {
                        withTimeoutOrNull(6_000) { personalHome() }.orEmpty()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                    ensureActive()
                    if (requestGeneration != homeGeneration || tracks.isEmpty()) return@launch
                    personalTracks = tracks
                    // A slow album/video shelf must not hold back an already available feed.
                    mutableHome.value = mutableHome.value.copy(
                        tracks = discoveryMix(),
                        personalized = true, failure = null)
                }
                launch {
                    // Related Music radios discover other artists. Artist-name searches alone
                    // mostly repeat the user's existing songs; they remain a useful fallback.
                    for (seed in plan.radioSeeds) {
                        val tracks = try {
                            withTimeoutOrNull(4_000L) { repository.relatedTracksPage(seed).tracks }.orEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }
                        ensureActive()
                        if (requestGeneration != homeGeneration) return@launch
                        if (tracks.isEmpty()) continue
                        radioTracks = streamingInterleaveDiscoveries(listOf(radioTracks, tracks))
                        mutableHome.value = mutableHome.value.copy(
                            tracks = discoveryMix(), personalized = true, failure = null)
                    }
                }
                val songs = async {
                    homeDiscoveries(plan) { discovery ->
                        if (requestGeneration == homeGeneration) {
                            publicTracks = discovery.first
                            mutableHome.value = mutableHome.value.copy(
                                tracks = if (personalTracks.isNotEmpty() || radioTracks.isNotEmpty() || publicTracks != null)
                                    discoveryMix()
                                    else publicTracks ?: mutableHome.value.tracks,
                                failure = discovery.second.takeIf { personalTracks.isEmpty() && radioTracks.isEmpty() },
                                personalized = personalTracks.isNotEmpty() || radioTracks.isNotEmpty() || plan.personalized)
                        }
                    }
                }
                val videos = async {
                    if (reuseShelves && previousHome.videoFailure == null) previousHome.videoTracks to null
                    else homePage(plan.videos)
                }
                val albums = async {
                    if (reuseShelves && previousHome.albumFailure == null) previousHome.albums to null
                    else homeAlbums(plan)
                }
                songs.await()
                ensureActive()
                if (requestGeneration != homeGeneration) return@supervisorScope
                val videoPage = videos.await()
                val albumPage = albums.await()
                ensureActive()
                if (requestGeneration != homeGeneration) return@supervisorScope
                val videoTracks = videoPage.first?.let { withContext(Dispatchers.Default) { streamingMusicVideos(it) } }
                mutableHome.value = mutableHome.value.copy(loading = false, loaded = true,
                    videoTracks = videoTracks ?: mutableHome.value.videoTracks,
                    albums = albumPage.first ?: mutableHome.value.albums,
                    videoFailure = videoPage.second, albumFailure = albumPage.second)
            }
        }
    }

    private suspend fun homePage(query: String): Pair<List<StreamingTrack>?, StreamingFailure?> = try {
        repository.searchMusicPage(query).tracks.distinctBy { it.id }.take(20) to null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (exception: Exception) {
        null to failureOf(exception)
    }

    private suspend fun homeDiscoveries(
        plan: StreamingHomeQueries,
        publish: (Pair<List<StreamingTrack>?, StreamingFailure?>) -> Unit
    ) {
        val pages = mutableListOf<Pair<List<StreamingTrack>?, StreamingFailure?>>()
        for ((index, query) in plan.discoveryQueries.take(3).withIndex()) {
            // Publish the main artist immediately. Extra seeds share the catalogue lock with
            // albums/videos, so give them a short budget rather than delaying a usable home.
            val page = if (index == 0) homePage(query)
                else withTimeoutOrNull(4_000L) { homePage(query) } ?: continue
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            pages += page
            val successful = pages.mapNotNull { it.first }
            publish(if (successful.isEmpty()) null to pages.firstNotNullOfOrNull { it.second }
                else streamingInterleaveDiscoveries(successful) to null)
        }
        // A broad cold-start query can legitimately contain only albums/compilations. Do not
        // cache an empty discovery screen as a successful session when there is no listening
        // history to seed radio. One independent Music query provides real songs for quick picks.
        val fallback = plan.fallbackDiscoveryQuery ?: return
        if (pages.any { !it.first.isNullOrEmpty() } || pages.any { it.second == StreamingFailure.BLOCKED }) return
        val recovered = withTimeoutOrNull(6_000L) { homePage(fallback) }
            ?: (null to StreamingFailure.NETWORK)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!recovered.first.isNullOrEmpty()) publish(recovered.first to null)
        else if (recovered.second != null) publish(null to recovered.second)
    }

    private suspend fun homeAlbums(plan: StreamingHomeQueries): Pair<List<StreamingAlbum>?, StreamingFailure?> = try {
        streamingRecommendedAlbums(plan.albumArtists, plan.albums, repository::searchAlbums) to null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (exception: Exception) {
        null to failureOf(exception)
    }

    fun openAlbum(album: StreamingAlbum, force: Boolean = false) {
        val safeAlbum = album.validated() ?: return
        if (!force && mutableAlbum.value.selected?.id == safeAlbum.id &&
            (mutableAlbum.value.loaded || mutableAlbum.value.loading)) return
        albumJob?.cancel()
        val requestGeneration = ++albumGeneration
        mutableAlbum.value = StreamingAlbumViewState(selected = safeAlbum, loading = true)
        albumJob = viewModelScope.launch {
            try {
                val result = repository.albumTracks(safeAlbum)
                ensureActive()
                if (requestGeneration != albumGeneration) return@launch
                mutableAlbum.value = StreamingAlbumViewState(selected = safeAlbum,
                    tracks = result.tracks.take(StreamingLibraryLimits.QUEUE), loaded = true,
                    truncated = result.truncated || result.tracks.size > StreamingLibraryLimits.QUEUE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                if (requestGeneration == albumGeneration) mutableAlbum.value = StreamingAlbumViewState(
                    selected = safeAlbum, loaded = true, failure = failureOf(exception))
            }
        }
    }

    fun closeAlbum() {
        albumJob?.cancel()
        albumGeneration++
        mutableAlbum.value = StreamingAlbumViewState()
    }

    fun restoreAccount() = accountOperation {
        it.restore(::requestAccountAuthorization)
        retryPendingFavorites()
    }
    fun refreshAccount() = accountOperation {
        it.refreshLibrary(authorize = ::requestAccountAuthorization)
        retryPendingFavorites()
    }

    private fun retryPendingFavorites() {
        val library = localLibrary ?: return
        if (favoriteSyncJob?.isActive == true) return
        favoriteSyncJob = viewModelScope.launch(Dispatchers.IO) {
            try { library.syncFavorites() }
            catch (cancelled: CancellationException) { throw cancelled }
            // Durable pending intents remain visible and will retry at the next refresh.
            catch (_: Exception) { }
        }
    }
    fun moreAccountPlaylists() = accountOperation {
        it.refreshLibrary(more = true, authorize = ::requestAccountAuthorization)
    }
    fun openAccountPlaylist(playlist: AccountPlaylist) = accountNavigation {
        it.openPlaylist(playlist, ::requestAccountAuthorization)
    }
    fun moreAccountTracks() = accountNavigation { it.loadPlaylistMore(::requestAccountAuthorization) }
    fun previousAccountTracks() = accountNavigation { it.loadPlaylistPrevious(::requestAccountAuthorization) }
    fun retryAccountTracks() = accountNavigation { it.retryPlaylistPage(::requestAccountAuthorization) }
    fun closeAccountPlaylist() = accountNavigation { it.closePlaylist() }
    fun saveAccountPlaylist(playlist: AccountPlaylist, restart: Boolean = false) = accountOperation { provider ->
        localLibrary?.let { provider.importPlaylist(playlist, it, ::requestAccountAuthorization, restart) }
    }
    fun cancelAccountImport() {
        if (accountState.value.importProgress?.running == true) accountNavigation { it.cancelImport() }
    }
    fun accountQueueFeedAfterTrack(playlistId: String, videoId: String, sourceIndex: Int? = null): StreamingQueueFeed? =
        accountProvider?.queueFeedAfterTrack(playlistId, videoId, sourceIndex)

    fun openLocalPlaylist(playlist: StreamingPlaylist, force: Boolean = false) {
        if (!force && mutablePlaylist.value.id == playlist.id && playlistVersion == playlist.updatedAtMs &&
            (mutablePlaylist.value.loaded || mutablePlaylist.value.loading)) return
        val library = localLibrary ?: run {
            mutablePlaylist.value = StreamingPlaylistViewState(
                id = playlist.id, tracks = playlist.tracks, loaded = true)
            return
        }
        playlistJob?.cancel()
        playlistVersion = playlist.updatedAtMs
        mutablePlaylist.value = StreamingPlaylistViewState(id = playlist.id, loading = true)
        playlistJob = viewModelScope.launch {
            try {
                val page = library.playlistTracksPage(playlist.id)
                ensureActive()
                mutablePlaylist.value = StreamingPlaylistViewState(
                    id = playlist.id, tracks = page.tracks, nextOffset = page.nextOffset, loaded = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutablePlaylist.value = mutablePlaylist.value.copy(loading = false, loaded = true, failed = true,
                    failedOffset = 0)
            }
        }
    }

    fun moreLocalTracks() {
        val offset = mutablePlaylist.value.nextOffset ?: return
        loadLocalTracksPage(offset)
    }

    fun previousLocalTracks() {
        val offset = mutablePlaylist.value.previousOffset ?: return
        loadLocalTracksPage(offset)
    }

    fun retryLocalTracks() {
        val offset = mutablePlaylist.value.failedOffset ?: return
        loadLocalTracksPage(offset)
    }

    private fun loadLocalTracksPage(offset: Int) {
        val library = localLibrary ?: return
        val previous = mutablePlaylist.value
        val id = previous.id ?: return
        if (previous.loading) return
        mutablePlaylist.value = previous.copy(loading = true, failed = false, failedOffset = null)
        playlistJob = viewModelScope.launch {
            try {
                val page = library.playlistTracksPage(id, offset)
                ensureActive()
                mutablePlaylist.value = previous.copy(tracks = page.tracks, offset = offset,
                    previousOffset = (offset - 100).coerceAtLeast(0).takeIf { offset > 0 },
                    nextOffset = page.nextOffset, loading = false, loaded = true, failed = false, failedOffset = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutablePlaylist.value = previous.copy(loading = false, failed = true, failedOffset = offset)
            }
        }
    }

    private fun accountOperation(action: suspend (GmsCoreCompanion) -> Unit) {
        val provider = accountProvider ?: return
        if (accountJob?.isActive == true) return
        accountJob = viewModelScope.launch { action(provider) }
    }

    private fun accountNavigation(action: suspend (GmsCoreCompanion) -> Unit) {
        val provider = accountProvider ?: return
        accountNavigationJob?.cancel()
        accountNavigationJob = viewModelScope.launch { action(provider) }
    }

    private suspend fun requestAccountAuthorization(intent: Intent) = authorizationMutex.withLock {
        val request = CompletableDeferred<Unit>()
        pendingAuthorization = request
        mutableAuthorization.value = StreamingAccountAuthorization(++authorizationId, intent)
        try {
            request.await()
        } finally {
            if (pendingAuthorization === request) {
                pendingAuthorization = null
                mutableAuthorization.value = null
            }
        }
    }

    fun completeAccountAuthorization(error: Exception? = null) {
        val request = pendingAuthorization ?: return
        if (error == null) request.complete(Unit) else request.completeExceptionally(error)
    }

    fun retry() {
        if (state.value.pageFailure != null && state.value.nextPageToken != null) loadMore()
        else search(state.value.query, immediate = true, force = true)
    }

    private fun failureOf(exception: Exception) =
        (exception as? StreamingException)?.failure ?: StreamingFailure.SERVICE

    private companion object {
        const val MAX_RESULTS = 500
        const val MAX_EMPTY_PAGES = 5
    }
}
