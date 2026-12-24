package code.name.monkey.retromusic.fragments.streaming

import android.content.res.Configuration
import android.os.Bundle
import android.view.MenuItem
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.getSystemService
import androidx.core.view.ViewCompat
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.view.updateLayoutParams
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.recyclerview.widget.LinearLayoutManager
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.MainActivity
import code.name.monkey.retromusic.databinding.FragmentStreamingBinding
import code.name.monkey.retromusic.extensions.accentColor
import code.name.monkey.retromusic.extensions.accentOutlineColor
import code.name.monkey.retromusic.streaming.StreamingFailure
import code.name.monkey.retromusic.streaming.StreamingContinueState
import code.name.monkey.retromusic.streaming.StreamingSessionCommands
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingLibraryLimits
import code.name.monkey.retromusic.streaming.StreamingLibraryCodec
import code.name.monkey.retromusic.streaming.StreamingPlaylist
import code.name.monkey.retromusic.streaming.StreamingAlbum
import code.name.monkey.retromusic.streaming.StreamingSearchPhase
import code.name.monkey.retromusic.streaming.StreamingSearchState
import code.name.monkey.retromusic.streaming.StreamingSessionViewModel
import code.name.monkey.retromusic.streaming.StreamingQueueFeed
import code.name.monkey.retromusic.streaming.StreamingQueueFeedSource
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingShuffleMode
import code.name.monkey.retromusic.streaming.StreamingViewModel
import code.name.monkey.retromusic.streaming.StreamingPlaybackService
import code.name.monkey.retromusic.streaming.jam.JamRepository
import code.name.monkey.retromusic.streaming.jam.JamRole
import code.name.monkey.retromusic.streaming.jam.JamSheet
import code.name.monkey.retromusic.streaming.account.StreamingAccountDialog
import code.name.monkey.retromusic.streaming.account.AccountPlaylist
import code.name.monkey.retromusic.wrapped.PlayerHistory
import code.name.monkey.retromusic.wrapped.bindWrapped
import code.name.monkey.retromusic.streaming.account.AccountPlaylistKind
import code.name.monkey.retromusic.streaming.account.AccountFailure
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadDialogs
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadsRepository
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadsSheet
import code.name.monkey.retromusic.streaming.toMediaItem
import code.name.monkey.retromusic.streaming.toLibraryTrack
import code.name.monkey.retromusic.streaming.streamingQueueWindow
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.StreamingTypography
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.bumptech.glide.Glide
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import code.name.monkey.retromusic.glide.streaming.loadStreamingArtwork
import com.bumptech.glide.RequestManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel

/** Discovery and the on-device online library share the activity's persistent playback session. */
class StreamingFragment : Fragment(R.layout.fragment_streaming) {
    private val viewModel: StreamingViewModel by viewModel()
    private val session: StreamingSessionViewModel by activityViewModel()
    private val favorites: code.name.monkey.retromusic.streaming.StreamingFavoritesViewModel by activityViewModel()
    private val library: StreamingLibraryRepository by inject()
    private val downloads: StreamingDownloadsRepository by inject()
    private val jam: JamRepository by inject()
    private var _binding: FragmentStreamingBinding? = null
    private val binding get() = _binding!!
    private lateinit var trackAdapter: StreamingTrackAdapter
    private lateinit var recentAdapter: StreamingTrackAdapter
    private lateinit var playlistAdapter: StreamingPlaylistAdapter
    private lateinit var accountPlaylistAdapter: RetroYtAccountPlaylistAdapter
    private lateinit var homeRecentAdapter: RetroYtHomeTrackAdapter
    private lateinit var homeFavoritesAdapter: RetroYtHomeTrackAdapter
    private lateinit var homeExploreAdapter: RetroYtHomeTrackAdapter
    private lateinit var homeQuickPicksAdapter: RetroYtHomeTrackAdapter
    private lateinit var homeForgottenAdapter: RetroYtHomeTrackAdapter
    private lateinit var homeVideosAdapter: RetroYtHomeTrackAdapter
    private lateinit var homeAlbumsAdapter: RetroYtHomeAlbumAdapter
    private lateinit var homePlaylistAdapter: RetroYtHomePlaylistAdapter
    private lateinit var homeAccountAdapter: RetroYtHomePlaylistAdapter
    private lateinit var artworkRequests: RequestManager
    private lateinit var sectionBack: OnBackPressedCallback
    private var continueArtworkKey: String? = null
    private var albumArtworkKey: String? = null
    private var launchedAuthorization = 0L
    private var collection = COLLECTION_RECENT
    private var showingLibrary = false
    private var showingHome = true
    private var dialog: androidx.appcompat.app.AlertDialog? = null
    private var rememberedQuery: String? = null
    private var libraryLoadFailed = false
    private var historyKey: List<String> = emptyList()
    private var renderedTrackPage: String? = null
    private var headerInsets: StreamingHeaderInsets? = null

    private val authorizeAccount = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.completeAccountAuthorization()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentStreamingBinding.bind(view)
        bindWrapped(binding.homeScreen.ytWrapped, PlayerHistory.RETRO_YT)
        showingLibrary = savedInstanceState?.getBoolean(KEY_LIBRARY) ?: viewModel.showingLibrary
        showingHome = savedInstanceState?.getBoolean(KEY_HOME) ?: viewModel.showingHome
        launchedAuthorization = savedInstanceState?.getLong(KEY_AUTHORIZATION) ?: 0L
        collection = savedInstanceState?.getString(KEY_COLLECTION) ?: viewModel.collection
        artworkRequests = Glide.with(this)
        setupInsets()
        if (PreferenceUtil.isLiquidGlass) {
            LiquidGlass.installPane(binding.resultsHeader, 20f, strong = true)
            LiquidGlass.installPane(binding.pageFooter, 24f, strong = true, marginHorizontal = 12f)
            binding.resultsContainer.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topToBottom = ConstraintLayout.LayoutParams.UNSET
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            }
            headerInsets = StreamingHeaderInsets(listOf(binding.toolbar, binding.sections,
                binding.discoveryHeader, binding.albumActions), binding.resultsContainer,
                listOf(binding.results, binding.homeScreen.root, binding.stateContainer)).also { it.attach() }
            // Keep separate lenses above the full-height scrolling canvas.
            binding.toolbar.bringToFront()
            binding.sections.bringToFront()
            binding.discoveryHeader.bringToFront()
            if (binding.albumActions.parent === binding.root) binding.albumActions.bringToFront()
            binding.pageFooter.bringToFront()
        }
        (activity as? MainActivity)?.setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        sectionBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                when {
                    showingLibrary && collection == COLLECTION_ACCOUNT_TRACKS -> selectCollection(COLLECTION_ACCOUNT)
                    showingLibrary -> selectCollection(COLLECTION_PLAYLISTS)
                    else -> openSection(SECTION_HOME)
                }
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, sectionBack)
        (requireActivity() as MenuHost).addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
                inflater.inflate(R.menu.menu_streaming, menu)
            }
            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
                    R.id.streaming_jam -> {
                        JamSheet.show(parentFragmentManager)
                        true
                    }
                    R.id.streaming_downloads -> {
                        StreamingDownloadsSheet.show(parentFragmentManager)
                        true
                    }
                    R.id.streaming_account -> {
                        showAccount()
                        true
                    }
                    else -> false
                }
            }
        }, viewLifecycleOwner, Lifecycle.State.STARTED)
        binding.searchInput.accentColor()
        binding.retrySearch.accentColor()
        binding.loading.accentColor()
        binding.collectionAction.accentOutlineColor()
        binding.stateAction.accentOutlineColor()
        binding.recentAll.accentOutlineColor()
        binding.pageMore.accentOutlineColor()
        binding.pagePrevious.accentOutlineColor()
        binding.pageLoading.accentColor()
        ViewCompat.setAccessibilityHeading(binding.resultsTitle, true)
        ViewCompat.setAccessibilityHeading(binding.stateTitle, true)
        ViewCompat.setAccessibilityHeading(binding.historyLabel, true)
        ViewCompat.setAccessibilityHeading(binding.continueTitle, true)
        trackAdapter = StreamingTrackAdapter(
            onPlay = { tracks, index ->
                if (!showingLibrary && !showingHome && !isAlbumOpen() && viewModel.state.value.videoOnly)
                    playVideo(tracks, index) else play(tracks, index)
            },
            onMore = ::showTrackActions
        )
        playlistAdapter = StreamingPlaylistAdapter(::openPlaylist)
        accountPlaylistAdapter = RetroYtAccountPlaylistAdapter(::openAccountPlaylist)
        recentAdapter = StreamingTrackAdapter(
            onPlay = { tracks, index -> play(tracks, index) },
            onMore = ::showTrackActions
        )
        binding.results.layoutManager = LinearLayoutManager(requireContext())
        binding.results.adapter = trackAdapter
        binding.results.itemAnimator = null
        binding.discoveryRecent.layoutManager = LinearLayoutManager(requireContext())
        binding.discoveryRecent.adapter = recentAdapter
        binding.discoveryRecent.itemAnimator = null
        setupHome()
        binding.sections.addTab(binding.sections.newTab().setText(R.string.retro_yt_home_title))
        binding.sections.addTab(binding.sections.newTab().setText(R.string.streaming_library))
        binding.sections.getTabAt(if (showingLibrary) 1 else 0)?.select()
        binding.sections.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                rememberSearchPosition()
                viewModel.closeAlbum()
                showingLibrary = tab.position == 1
                viewModel.showingLibrary = showingLibrary
                if (!showingLibrary) {
                    showingHome = viewModel.state.value.query.isBlank()
                    viewModel.showingHome = showingHome
                }
                hideKeyboard()
                render()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (tab.position == 0) openSection(SECTION_HOME)
            }
        })
        binding.collections.check(when (collection) {
            COLLECTION_FAVORITES -> R.id.favorites
            COLLECTION_RECENT -> R.id.recent
            COLLECTION_ACCOUNT, COLLECTION_ACCOUNT_TRACKS -> R.id.accountCollection
            else -> R.id.playlists
        })
        binding.collections.setOnCheckedStateChangeListener { _, checked ->
            collection = when (checked.firstOrNull()) {
                R.id.favorites -> COLLECTION_FAVORITES
                R.id.playlists -> COLLECTION_PLAYLISTS
                R.id.accountCollection -> COLLECTION_ACCOUNT
                else -> COLLECTION_RECENT
            }
            viewModel.collection = collection
            render()
        }
        // The playlist chip stays checked while an individual playlist is open.
        // Tapping it again must return to the full playlist collection.
        binding.playlists.setOnClickListener {
            collection = COLLECTION_PLAYLISTS
            viewModel.collection = collection
            render()
        }
        binding.accountCollection.setOnClickListener { selectCollection(COLLECTION_ACCOUNT) }
        binding.searchQuery.setText(viewModel.state.value.query)
        binding.videoFilter.isChecked = viewModel.state.value.videoOnly
        binding.videoFilter.setOnCheckedChangeListener { _, checked -> viewModel.setSearchVideos(checked) }
        binding.searchQuery.doAfterTextChanged {
            val query = it?.toString().orEmpty()
            if (query.isNotBlank()) {
                showingHome = false
                viewModel.showingHome = false
            }
            viewModel.search(query)
        }
        binding.searchQuery.setOnFocusChangeListener { _, focused ->
            if (focused && showingHome && !showingLibrary) {
                showingHome = false
                viewModel.showingHome = false
                render()
            }
        }
        binding.searchQuery.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                viewModel.search(binding.searchQuery.text?.toString().orEmpty(), immediate = true)
                hideKeyboard()
                true
            }
        }
        binding.focus.setOnClickListener { searchSuggestion(getString(R.string.streaming_query_focus)) }
        binding.relax.setOnClickListener { searchSuggestion(getString(R.string.streaming_query_relax)) }
        binding.energy.setOnClickListener { searchSuggestion(getString(R.string.streaming_query_energy)) }
        binding.retrySearch.setOnClickListener {
            when {
                isAlbumOpen() -> viewModel.album.value.selected?.let { viewModel.openAlbum(it, force = true) }
                showingLibrary && collection == COLLECTION_ACCOUNT -> viewModel.refreshAccount()
                showingLibrary && collection == COLLECTION_ACCOUNT_TRACKS ->
                    viewModel.accountState.value.selectedPlaylist?.let(viewModel::openAccountPlaylist)
                showingLibrary && viewModel.playlist.value.id == collection ->
                    library.state.value.playlists.firstOrNull { it.id == collection }?.let {
                        viewModel.openLocalPlaylist(it, force = true)
                    }
                showingLibrary -> loadLibrary()
                else -> viewModel.retry()
            }
        }
        binding.collectionAction.setOnClickListener {
            if (isAlbumOpen()) addAlbumToQueue() else showCollectionActions()
        }
        binding.albumPlayAll.accentOutlineColor()
        binding.albumSave.accentOutlineColor()
        binding.albumPlayAll.setOnClickListener { play(viewModel.album.value.tracks, 0) }
        binding.albumSave.setOnClickListener { saveAlbum() }
        binding.stateAction.setOnClickListener {
            when {
                showingLibrary && collection == COLLECTION_PLAYLISTS ->
                    StreamingLibraryDialogs.editPlaylist(this, library)
                showingLibrary && collection in listOf(COLLECTION_ACCOUNT, COLLECTION_ACCOUNT_TRACKS) -> showAccount()
                showingLibrary -> {
                    openSection(SECTION_SEARCH)
                    binding.searchQuery.setText("")
                    focusSearch()
                }
                else -> focusSearch()
            }
        }
        binding.recentAll.setOnClickListener {
            selectCollection(COLLECTION_RECENT)
        }
        binding.pageMore.setOnClickListener {
            when {
                !showingLibrary -> viewModel.loadMore()
                collection == COLLECTION_ACCOUNT -> viewModel.moreAccountPlaylists()
                collection == COLLECTION_ACCOUNT_TRACKS -> {
                    if (viewModel.accountState.value.trackFailure != null) viewModel.retryAccountTracks()
                    else viewModel.moreAccountTracks()
                }
                else -> {
                    if (viewModel.playlist.value.failed) viewModel.retryLocalTracks()
                    else viewModel.moreLocalTracks()
                }
            }
        }
        binding.pagePrevious.setOnClickListener {
            if (collection == COLLECTION_ACCOUNT_TRACKS) viewModel.previousAccountTracks()
            else viewModel.previousLocalTracks()
        }
        parentFragmentManager.setFragmentResultListener(StreamingAccountDialog.IMPORTED_RESULT, viewLifecycleOwner) { _, result ->
            val playlistId = result.getString("playlistId") ?: return@setFragmentResultListener
            binding.sections.getTabAt(1)?.select()
            binding.collections.check(R.id.playlists)
            collection = playlistId
            viewModel.collection = collection
            render()
        }
        parentFragmentManager.setFragmentResultListener(StreamingAccountDialog.OPEN_RESULT, viewLifecycleOwner) { _, result ->
            val id = result.getString("playlistId") ?: return@setFragmentResultListener
            binding.sections.getTabAt(1)?.select()
            viewModel.accountState.value.playlists.firstOrNull { it.id == id }?.let(::openAccountPlaylist)
        }
        session.connect()
        loadLibrary()
        viewModel.restoreAccount()
        if (savedInstanceState == null && arguments?.containsKey(ARG_SECTION) == true) {
            openSection(arguments?.getString(ARG_SECTION) ?: SECTION_HOME)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.state.collect { state ->
                        if (state.phase == StreamingSearchPhase.RESULTS && state.query != rememberedQuery) {
                            rememberedQuery = state.query
                            mutateLibrary { library.rememberSearch(state.query) }
                        }
                        render()
                    }
                }
                launch {
                    library.state.map { snapshot ->
                        snapshot.copy(playback = snapshot.playback.copy(positionMs = 0L))
                    }.distinctUntilChanged().collect { render() }
                }
                launch { viewModel.home.collect { if (showingHome && !showingLibrary) renderHome() } }
                launch { viewModel.album.collect { if (isAlbumOpen()) render() } }
                launch { viewModel.accountState.collect { render() } }
                launch { viewModel.playlist.collect { if (showingLibrary) render() } }
                launch {
                    viewModel.authorization.collect { request ->
                        if (request != null && request.id != launchedAuthorization) {
                            launchedAuthorization = request.id
                            try { authorizeAccount.launch(request.intent) }
                            catch (exception: Exception) { viewModel.completeAccountAuthorization(exception) }
                        }
                    }
                }
                launch { session.revision.collect {
                    renderPlayback()
                    if (showingHome && !showingLibrary) renderContinue()
                } }
                launch {
                    session.connectionError.collect { failed ->
                        if (failed) Snackbar.make(binding.root, R.string.streaming_connection_error, Snackbar.LENGTH_LONG)
                            .setAction(R.string.streaming_retry) { session.connect() }.show()
                    }
                }
            }
        }
    }

    private fun setupInsets() {
        val root = binding.root
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(if (PreferenceUtil.isFullScreenMode)
                WindowInsetsCompat.Type.displayCutout() else
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.updatePadding(left = maxOf(bars.left, keyboard.left), top = bars.top,
                right = maxOf(bars.right, keyboard.right), bottom = keyboard.bottom)
            (activity as? MainActivity)?.refreshGlassContentInsets()
            insets
        }
        root.doOnAttach { ViewCompat.requestApplyInsets(it) }
    }

    private fun render() {
        if (_binding == null) return
        viewModel.setHomeVisible(showingHome && !showingLibrary &&
            viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        if (showingHome && !showingLibrary && viewModel.home.value.query.isBlank() &&
            viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            viewModel.loadHome(getString(R.string.retro_yt_home_discover_query))
        }
        val albumOpen = isAlbumOpen()
        binding.discoveryHeader.updatePadding(top = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 0 else (8 * resources.displayMetrics.density).toInt())
        binding.searchInput.isVisible = !showingLibrary && !albumOpen
        binding.videoFilter.isVisible = !showingLibrary && !showingHome && !albumOpen
        binding.libraryFilters.isVisible = showingLibrary
        binding.collectionAction.isVisible = showingLibrary
        binding.homeScreen.root.isVisible = showingHome && !showingLibrary
        binding.albumArtwork.isVisible = albumOpen
        binding.albumActions.isVisible = albumOpen
        binding.resultsText.isVisible = albumOpen || resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        sectionBack.isEnabled = if (showingLibrary) collection !in listOf(
            COLLECTION_RECENT, COLLECTION_FAVORITES, COLLECTION_PLAYLISTS, COLLECTION_ACCOUNT)
            else !showingHome
        if (sectionBack.isEnabled) binding.toolbar.setNavigationIcon(R.drawable.ic_arrow_back)
        else binding.toolbar.navigationIcon = null
        when {
            albumOpen -> renderAlbum()
            showingLibrary && collection in listOf(COLLECTION_ACCOUNT, COLLECTION_ACCOUNT_TRACKS) -> renderAccountLibrary()
            showingLibrary -> renderLibrary()
            showingHome -> renderHome()
            else -> renderSearch(viewModel.state.value)
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setHomeVisible(showingHome && !showingLibrary)
        if (showingHome && !showingLibrary) viewModel.loadHome(getString(R.string.retro_yt_home_discover_query))
    }

    override fun onStop() {
        viewModel.setHomeVisible(false)
        super.onStop()
    }

    private fun setupHome() {
        val home = binding.homeScreen
        StreamingTypography.configureCard(home.homeContinueSong, home.homeContinueArtist)
        homeRecentAdapter = RetroYtHomeTrackAdapter(::play, ::showTrackActions)
        homeFavoritesAdapter = RetroYtHomeTrackAdapter(::play, ::showTrackActions)
        homeExploreAdapter = RetroYtHomeTrackAdapter(::play, ::showTrackActions)
        homeQuickPicksAdapter = RetroYtHomeTrackAdapter({ tracks, index ->
            tracks.getOrNull(index)?.let(::playRadioSeed)
        }, ::showTrackActions, compact = true)
        homeForgottenAdapter = RetroYtHomeTrackAdapter(::play, ::showTrackActions)
        homeVideosAdapter = RetroYtHomeTrackAdapter(::playVideo, ::showTrackActions, videoStyle = true)
        homeAlbumsAdapter = RetroYtHomeAlbumAdapter(::openAlbum)
        homePlaylistAdapter = RetroYtHomePlaylistAdapter(::openHomePlaylist)
        homeAccountAdapter = RetroYtHomePlaylistAdapter(::openHomePlaylist)
        listOf(home.homeRecents to homeRecentAdapter, home.homeFavorites to homeFavoritesAdapter,
            home.homeQuickPicks to homeQuickPicksAdapter, home.homeForgotten to homeForgottenAdapter,
            home.homeVideos to homeVideosAdapter, home.homeAlbums to homeAlbumsAdapter,
            home.homeExplore to homeExploreAdapter, home.homePlaylists to homePlaylistAdapter,
            home.homeAccountPlaylists to homeAccountAdapter).forEach { (view, adapter) ->
            view.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            view.adapter = adapter
            view.itemAnimator = null
        }
        home.homeQuickPicks.layoutManager = androidx.recyclerview.widget.GridLayoutManager(
            requireContext(), 3, LinearLayoutManager.HORIZONTAL, false)
        listOf(home.homeContinueTitle, home.homeRecentTitle, home.homeFavoritesTitle,
            home.homeQuickPicksTitle, home.homeForgottenTitle, home.homeVideosTitle, home.homeAlbumsTitle,
            home.homePlaylistsTitle, home.homeAccountTitle, home.homeExploreTitle).forEach {
            ViewCompat.setAccessibilityHeading(it, true)
        }
        listOf(home.homeRecentAll, home.homeFavoritesAll, home.homePlaylistsAll, home.homeAccountAll,
            home.homeVideosBrowse, home.homeAlbumsBrowse,
            home.homeRefresh, home.homeRetry).forEach { it.accentOutlineColor() }
        home.homeLoading.accentColor()
        home.homeFavoritesShortcut.setOnClickListener { selectCollection(COLLECTION_FAVORITES) }
        home.homeDownloadsShortcut.setOnClickListener { StreamingDownloadsSheet.show(parentFragmentManager) }
        home.homeRandomShortcut.setOnClickListener { playRandomRadio() }
        home.homeVideosBrowse.setOnClickListener {
            binding.videoFilter.isChecked = true
            searchSuggestion(getString(R.string.retro_yt_home_video_query))
        }
        home.homeAlbumsBrowse.setOnClickListener { home.homeRefresh.performClick() }
        home.homePlaylistsShortcut.setOnClickListener { selectCollection(COLLECTION_PLAYLISTS) }
        home.homeAccountShortcut.setOnClickListener {
            if (viewModel.accountState.value.connected) selectCollection(COLLECTION_ACCOUNT) else showAccount()
        }
        home.homeRecentAll.setOnClickListener { selectCollection(COLLECTION_RECENT) }
        home.homeFavoritesAll.setOnClickListener { selectCollection(COLLECTION_FAVORITES) }
        home.homePlaylistsAll.setOnClickListener { selectCollection(COLLECTION_PLAYLISTS) }
        home.homeAccountAll.setOnClickListener { selectCollection(COLLECTION_ACCOUNT) }
        home.homeRefresh.setOnClickListener {
            viewModel.loadHome(getString(R.string.retro_yt_home_discover_query), force = true)
        }
        home.homeRetry.setOnClickListener { home.homeRefresh.performClick() }
        home.homeContinuePlay.setOnClickListener { continuePlayback() }
        home.homeContinueCard.setOnClickListener { continuePlayback(openPlayer = true) }
    }

    private fun isAlbumOpen(): Boolean = !showingHome && !showingLibrary && viewModel.album.value.selected != null

    private fun openAlbum(album: StreamingAlbum) {
        binding.sections.getTabAt(0)?.select()
        binding.searchQuery.setText("")
        showingHome = false
        showingLibrary = false
        viewModel.showingHome = false
        viewModel.showingLibrary = false
        viewModel.openAlbum(album)
        hideKeyboard()
        render()
    }

    private fun renderAlbum() {
        val state = viewModel.album.value
        val album = state.selected ?: return
        if (binding.results.adapter !== trackAdapter) binding.results.adapter = trackAdapter
        submitTracks(state.tracks, if (state.loaded) "album:${album.id}" else null)
        binding.resultsHeader.isVisible = true
        binding.resultsTitle.isVisible = true
        binding.resultsTitle.text = album.title
        binding.resultsSummary.isVisible = true
        val count = resources.getQuantityString(R.plurals.streaming_discovery_song_count, state.tracks.size, state.tracks.size)
        binding.resultsSummary.text = listOf(album.artist, count.takeIf { state.loaded }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" · ")
        binding.collectionAction.isVisible = true
        // Keep the album title readable beside its artwork; the icon retains its
        // complete accessible label and the play/save actions are below the header.
        binding.collectionAction.text = null
        binding.collectionAction.setIconResource(R.drawable.ic_queue_music)
        binding.collectionAction.contentDescription = getString(R.string.retro_yt_album_add_queue)
        binding.collectionAction.isEnabled = state.tracks.isNotEmpty() && !state.loading
        binding.albumPlayAll.isEnabled = state.tracks.isNotEmpty() && !state.loading
        binding.albumSave.isEnabled = state.tracks.isNotEmpty() && !state.loading && !state.truncated
        binding.results.isVisible = state.tracks.isNotEmpty()
        binding.stateContainer.isVisible = state.tracks.isEmpty()
        binding.loading.isVisible = state.loading
        binding.stateIcon.isVisible = !state.loading
        binding.stateIcon.setImageResource(R.drawable.ic_library_music)
        binding.stateTitle.setText(when {
            state.loading -> R.string.retro_yt_album_loading
            state.failure != null -> R.string.retro_yt_album_load_error
            else -> R.string.streaming_playlist_empty_title
        })
        binding.stateMessage.isVisible = state.failure != null
        binding.stateMessage.setText(R.string.retro_yt_album_retry_message)
        binding.retrySearch.isVisible = state.failure != null && !state.loading
        binding.stateAction.isVisible = false
        binding.moods.isVisible = false
        binding.historyLabel.isVisible = false
        binding.searchHistory.isVisible = false
        binding.recentHeader.isVisible = false
        binding.discoveryRecent.isVisible = false
        renderPageFooter(more = false, loading = false, failed = state.truncated)
        // A truncated collection is explicit and cannot be saved as a complete album.
        if (state.truncated) {
            binding.pageMore.isVisible = false
            binding.pageError.setText(R.string.retro_yt_album_truncated)
        }
        val albumArtwork = StreamingArtwork("album:${album.id}", album.thumbnailUrl).forContext(requireContext())
        val key = albumArtwork.requestKey
        if (albumArtworkKey != key) {
            albumArtworkKey = key
            artworkRequests.loadStreamingArtwork(albumArtwork, binding.albumArtwork).placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art).centerCrop().into(binding.albumArtwork)
        }
        renderPlayback()
    }

    private fun addAlbumToQueue() {
        val tracks = viewModel.album.value.tracks
        if (tracks.isEmpty()) return
        session.withController { player ->
            if (player.mediaItemCount + tracks.size > StreamingLibraryLimits.QUEUE) showMessage(R.string.streaming_queue_full)
            else {
                player.addMediaItems(tracks.map { it.toMediaItem() })
                showMessage(R.string.streaming_added_to_queue)
            }
        }
    }

    private fun saveAlbum() {
        val state = viewModel.album.value
        val album = state.selected ?: return
        if (!state.loaded || state.truncated || state.tracks.isEmpty()) return
        mutateLibrary {
            val name = StreamingLibraryCodec.normalizeName(album.title)
            val exists = withContext(Dispatchers.Default) {
                val ids = state.tracks.map { it.id }
                library.state.value.playlists.any { playlist ->
                    playlist.name == name && playlist.tracks.map { it.id } == ids
                }
            }
            if (!exists) library.createPlaylist(name, state.tracks)
            showMessage(R.string.retro_yt_album_saved)
        }
    }

    private fun renderHome() {
        if (_binding == null) return
        binding.results.isVisible = false
        binding.stateContainer.isVisible = false
        binding.resultsHeader.isVisible = false
        binding.pageFooter.isVisible = false
        (activity as? MainActivity)?.refreshGlassContentInsets()
        val home = binding.homeScreen
        val snapshot = library.state.value
        val recent = snapshot.recentlyPlayed.take(8).map { it.track }
        home.homeRecentHeader.isVisible = recent.isNotEmpty()
        home.homeRecents.isVisible = recent.isNotEmpty()
        homeRecentAdapter.submitList(recent)
        val favorites = snapshot.favorites.take(8)
        home.homeFavoritesHeader.isVisible = favorites.isNotEmpty()
        home.homeFavorites.isVisible = favorites.isNotEmpty()
        homeFavoritesAdapter.submitList(favorites)
        val playlists = snapshot.playlists.take(8).map {
            RetroYtHomePlaylist(it.id, it.name, it.tracks.firstOrNull()?.thumbnailUrl, it.trackCount,
                artworkTrackId = it.tracks.firstOrNull()?.id)
        }
        home.homePlaylistsHeader.isVisible = playlists.isNotEmpty()
        home.homePlaylists.isVisible = playlists.isNotEmpty()
        homePlaylistAdapter.submitList(playlists)
        val account = viewModel.accountState.value
        val accountPlaylists = account.playlists.take(12).map {
            RetroYtHomePlaylist(it.id, accountPlaylistTitle(it), it.thumbnailUrl, it.itemCount, account = true)
        }
        home.homeAccountHeader.isVisible = account.connected && accountPlaylists.isNotEmpty()
        home.homeAccountPlaylists.isVisible = account.connected && accountPlaylists.isNotEmpty()
        homeAccountAdapter.submitList(accountPlaylists)
        val discovery = viewModel.home.value
        home.homeQuickPicksTitle.isVisible = discovery.quickPicks.isNotEmpty()
        home.homeQuickPicks.isVisible = discovery.quickPicks.isNotEmpty()
        homeQuickPicksAdapter.submitList(discovery.quickPicks)
        home.homeForgottenTitle.isVisible = discovery.forgottenFavorites.isNotEmpty()
        home.homeForgotten.isVisible = discovery.forgottenFavorites.isNotEmpty()
        homeForgottenAdapter.submitList(discovery.forgottenFavorites)
        home.homeVideosTitle.isVisible = discovery.loaded || discovery.videoTracks.isNotEmpty()
        home.homeVideos.isVisible = discovery.videoTracks.isNotEmpty()
        home.homeVideosBrowse.isVisible = discovery.loaded && !discovery.loading && discovery.videoTracks.isEmpty()
        homeVideosAdapter.submitList(discovery.videoTracks)
        home.homeAlbumsTitle.isVisible = discovery.loaded || discovery.albums.isNotEmpty()
        home.homeAlbums.isVisible = discovery.albums.isNotEmpty()
        home.homeAlbumsBrowse.isVisible = discovery.loaded && !discovery.loading && discovery.albums.isEmpty()
        homeAlbumsAdapter.submitList(discovery.albums)
        home.homeRandomShortcut.isEnabled = discovery.quickPicks.isNotEmpty() || discovery.tracks.isNotEmpty()
        home.homeExplore.isVisible = discovery.tracks.isNotEmpty()
        homeExploreAdapter.submitList(discovery.tracks)
        home.homeLoading.isVisible = discovery.loading
        home.homeRefresh.isEnabled = !discovery.loading
        val failed = discovery.failure != null || discovery.videoFailure != null || discovery.albumFailure != null
        home.homeError.isVisible = failed ||
            (discovery.loaded && !discovery.loading && discovery.tracks.isEmpty())
        home.homeError.setText(if (failed) R.string.retro_yt_home_refresh_error
            else R.string.retro_yt_home_explore_empty)
        home.homeRetry.isVisible = failed && !discovery.loading
        renderContinue()
    }

    private fun continueState(): StreamingContinueState {
        val player = session.controller.value
        val media = player?.currentMediaItem
        val currentTrack = media?.let {
            val metadata = it.mediaMetadata
            StreamingTrack(it.mediaId, metadata.title?.toString().orEmpty(),
                metadata.artist?.toString().orEmpty(), player?.duration?.coerceAtLeast(0L) ?: 0L, metadata.artworkUri?.toString())
        }
        val snapshot = library.state.value
        return StreamingContinueState.from(currentTrack, controllerConnected = player != null,
            queueReady = player?.sessionExtras?.getBoolean(StreamingSessionCommands.KEY_QUEUE_READY) == true,
            queueHeld = player?.sessionExtras?.getBoolean(StreamingSessionCommands.KEY_QUEUE_HELD) == true,
            saved = snapshot.playback, recentTrack = snapshot.recentlyPlayed.firstOrNull()?.track)
    }

    private fun renderContinue() {
        if (_binding == null) return
        val home = binding.homeScreen
        val state = continueState()
        val track = state.track
        home.homeContinueSection.isVisible = track != null
        if (track == null) return
        home.homeContinueTitle.setText(if (state.mode == StreamingContinueState.Mode.REPLAY ||
            state.mode == StreamingContinueState.Mode.LOADING)
            R.string.retro_yt_play_again else R.string.retro_yt_home_continue)
        StreamingTypography.setText(home.homeContinueSong, track.title)
        StreamingTypography.setText(home.homeContinueArtist, track.artist)
        home.homeContinuePlay.setIconResource(if (session.controller.value?.isPlaying == true)
            R.drawable.ic_pause else R.drawable.ic_play_arrow)
        home.homeContinuePlay.contentDescription = getString(if (session.controller.value?.isPlaying == true)
            R.string.streaming_pause else R.string.streaming_play)
        val media = session.controller.value?.currentMediaItem
        val artwork = (if (media != null && media.mediaId == track.id) StreamingArtwork.media(media)
            else StreamingArtwork.track(track)).forContext(requireContext())
        val artworkKey = artwork.requestKey
        if (continueArtworkKey != artworkKey) {
            continueArtworkKey = artworkKey
            artworkRequests.loadStreamingArtwork(artwork, home.homeContinueArtwork).placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art).centerCrop().into(home.homeContinueArtwork)
        }
    }

    private fun continuePlayback(openPlayer: Boolean = false) {
        val state = continueState()
        val player = session.controller.value
        when {
            state.mode == StreamingContinueState.Mode.CURRENT && openPlayer -> StreamingPlayerSheet.show(parentFragmentManager)
            state.mode == StreamingContinueState.Mode.CURRENT && player?.isPlaying == true -> player.pause()
            state.mode == StreamingContinueState.Mode.CURRENT || state.mode == StreamingContinueState.Mode.RESUME -> {
                session.resumePlayback()
                if (openPlayer) StreamingPlayerSheet.show(parentFragmentManager)
            }
            state.mode == StreamingContinueState.Mode.REPLAY -> state.track?.let { play(listOf(it), 0) }
            state.mode == StreamingContinueState.Mode.LOADING -> {
                session.connect()
                viewLifecycleOwner.lifecycleScope.launch {
                    val ready = withTimeoutOrNull(8_000L) {
                        session.controller.filterNotNull().first()
                        session.revision.first {
                            session.controller.value?.sessionExtras?.getBoolean(StreamingSessionCommands.KEY_QUEUE_READY) == true
                        }
                        true
                    }
                    if (_binding != null) {
                        if (ready == true) continuePlayback(openPlayer) else showMessage(R.string.streaming_library_error)
                    }
                }
            }
        }
    }

    fun openSection(section: String) {
        if (_binding == null) return
        rememberSearchPosition()
        viewModel.closeAlbum()
        val librarySection = section == SECTION_LIBRARY
        val tab = if (librarySection) 1 else 0
        if (binding.sections.selectedTabPosition != tab) binding.sections.getTabAt(tab)?.select()
        showingLibrary = librarySection
        showingHome = section != SECTION_SEARCH
        viewModel.showingLibrary = showingLibrary
        viewModel.showingHome = showingHome
        hideKeyboard()
        render()
        if (section == SECTION_SEARCH) focusSearch()
    }

    private fun selectCollection(selected: String) {
        viewModel.closeAlbum()
        if (collection == COLLECTION_ACCOUNT_TRACKS && selected != COLLECTION_ACCOUNT_TRACKS) viewModel.closeAccountPlaylist()
        if (binding.sections.selectedTabPosition != 1) binding.sections.getTabAt(1)?.select()
        binding.collections.check(when (selected) {
            COLLECTION_RECENT -> R.id.recent
            COLLECTION_FAVORITES -> R.id.favorites
            COLLECTION_ACCOUNT, COLLECTION_ACCOUNT_TRACKS -> R.id.accountCollection
            else -> R.id.playlists
        })
        collection = selected
        viewModel.collection = selected
        val selectedChip = binding.collections.findViewById<View>(binding.collections.checkedChipId)
        selectedChip?.post {
            if (_binding != null && binding.libraryFilters.isVisible) {
                val viewport = binding.libraryFilters
                viewport.smoothScrollTo(selectedChip.left - (viewport.width - selectedChip.width) / 2, 0)
            }
        }
        showingLibrary = true
        viewModel.showingLibrary = true
        render()
    }

    private fun openHomePlaylist(item: RetroYtHomePlaylist) {
        if (item.account) viewModel.accountState.value.playlists.firstOrNull { it.id == item.id }?.let(::openAccountPlaylist)
        else library.state.value.playlists.firstOrNull { it.id == item.id }?.let(::openPlaylist)
    }

    private fun openAccountPlaylist(playlist: AccountPlaylist) {
        viewModel.openAccountPlaylist(playlist)
        selectCollection(COLLECTION_ACCOUNT_TRACKS)
    }

    private fun showAccount() {
        if (parentFragmentManager.findFragmentByTag(StreamingAccountDialog.TAG) == null)
            StreamingAccountDialog().show(parentFragmentManager, StreamingAccountDialog.TAG)
    }

    private fun accountPlaylistTitle(playlist: AccountPlaylist): String =
        if (playlist.kind == AccountPlaylistKind.LIKED_MUSIC) getString(R.string.retro_yt_home_liked_music) else playlist.title

    private fun renderPageFooter(more: Boolean, loading: Boolean, failed: Boolean, previous: Boolean = false) {
        binding.pageFooter.isVisible = more || loading || failed || previous
        (activity as? MainActivity)?.refreshGlassContentInsets()
        binding.pageLoading.isVisible = loading
        binding.pageError.isVisible = failed
        binding.pageError.setText(R.string.retro_yt_home_page_error)
        binding.pageMore.isEnabled = !loading
        binding.pageMore.isVisible = more || loading || failed
        binding.pagePrevious.isVisible = previous
        binding.pagePrevious.isEnabled = !loading
        binding.pageMore.setText(when {
            loading -> R.string.retro_yt_home_loading_more
            failed -> R.string.streaming_retry
            collection == COLLECTION_ACCOUNT_TRACKS && showingLibrary -> R.string.account_next_page
            else -> R.string.retro_yt_home_more
        })
    }

    private fun renderAccountLibrary() {
        val state = viewModel.accountState.value
        val inPlaylist = collection == COLLECTION_ACCOUNT_TRACKS
        val playlist = state.selectedPlaylist
        val tracks = if (inPlaylist) state.tracks else emptyList()
        val hasContent = if (inPlaylist) tracks.isNotEmpty() else state.playlists.isNotEmpty()
        val loading = if (inPlaylist) state.tracksLoading else state.loading
        val failure = if (inPlaylist) state.trackFailure else state.failure
        binding.resultsHeader.isVisible = true
        binding.resultsTitle.text = if (inPlaylist && playlist != null) accountPlaylistTitle(playlist)
            else getString(R.string.retro_yt_home_account_library)
        binding.resultsSummary.isVisible = state.connected
        val count = if (inPlaylist) tracks.size else state.playlists.size
        binding.resultsSummary.text = resources.getQuantityString(if (inPlaylist)
            R.plurals.streaming_discovery_song_count else R.plurals.streaming_discovery_playlist_count, count, count)
        if (inPlaylist && state.tracksHasPrevious) {
            binding.resultsSummary.text = getString(R.string.account_page_count, tracks.size)
        } else if (inPlaylist && playlist?.itemCount != null && playlist.itemCount > tracks.size) {
            binding.resultsSummary.text = resources.getQuantityString(
                R.plurals.retro_yt_home_loaded_song_count, playlist.itemCount, tracks.size, playlist.itemCount)
        }
        if (inPlaylist) {
            if (binding.results.adapter !== trackAdapter) binding.results.adapter = trackAdapter
            submitTracks(tracks, if (!state.tracksLoading)
                "account:${playlist?.id}:${state.tracksPageToken.orEmpty()}" else null)
        } else {
            if (binding.results.adapter !== accountPlaylistAdapter) binding.results.adapter = accountPlaylistAdapter
            accountPlaylistAdapter.submitList(state.playlists)
        }
        binding.collectionAction.isVisible = state.connected
        val importing = state.importProgress?.running == true
        if (importing) state.importProgress?.savedTrackCount?.let {
            binding.resultsSummary.text = resources.getQuantityString(R.plurals.retro_yt_home_saved_count, it, it)
        }
        state.importProgress?.takeIf { !it.running && it.playlistId == playlist?.id }?.let {
            binding.resultsSummary.text = when (it.status) {
                code.name.monkey.retromusic.streaming.account.AccountImportStatus.COMPLETE ->
                    getString(R.string.import_status_complete, it.savedTrackCount)
                code.name.monkey.retromusic.streaming.account.AccountImportStatus.PARTIAL ->
                    getString(R.string.import_status_partial, it.savedTrackCount)
                else -> getString(R.string.import_status_failed)
            }
        }
        binding.collectionAction.isEnabled = importing || (!loading && (!inPlaylist || hasContent))
        binding.collectionAction.setText(if (importing) android.R.string.cancel
            else if (inPlaylist) R.string.streaming_save else R.string.retro_yt_home_refresh)
        binding.collectionAction.setIconResource(if (importing) R.drawable.ic_close
            else if (inPlaylist) R.drawable.ic_library_add else R.drawable.ic_refresh)
        binding.collectionAction.contentDescription = getString(if (importing) android.R.string.cancel
            else if (inPlaylist) R.string.retro_yt_home_save_playlist else R.string.retro_yt_home_refresh)
        binding.results.isVisible = hasContent
        binding.stateContainer.isVisible = !hasContent
        binding.loading.isVisible = loading && !hasContent
        binding.stateIcon.isVisible = !loading
        binding.stateIcon.setImageResource(R.drawable.ic_account)
        binding.stateTitle.setText(when {
            !state.connected -> R.string.retro_yt_home_connect
            loading -> R.string.retro_yt_home_loading_more
            failure != null -> R.string.streaming_error_title
            inPlaylist -> R.string.account_playlist_empty
            else -> R.string.retro_yt_home_account_empty
        })
        binding.stateMessage.isVisible = failure != null && !loading
        failure?.let { binding.stateMessage.setText(when (it) {
            AccountFailure.ACCESS_DENIED -> R.string.account_error_access
            AccountFailure.SESSION_EXPIRED -> R.string.account_error_expired
            AccountFailure.PROVIDER -> R.string.account_error_provider
            AccountFailure.TIMEOUT -> R.string.account_error_timeout
            AccountFailure.INVALID_RESPONSE -> R.string.account_playlist_read_error
            else -> R.string.account_error_network
        }) }
        binding.retrySearch.isVisible = state.connected && failure != null && !hasContent
        binding.stateAction.isVisible = !state.connected
        binding.stateAction.setText(R.string.retro_yt_home_connect)
        binding.stateAction.setIconResource(R.drawable.ic_account)
        binding.moods.isVisible = false
        binding.historyLabel.isVisible = false
        binding.searchHistory.isVisible = false
        binding.recentHeader.isVisible = false
        binding.discoveryRecent.isVisible = false
        renderPageFooter(if (inPlaylist) state.tracksNextPageToken != null else state.nextPageToken != null,
            loading && hasContent, failure != null && hasContent, inPlaylist && state.tracksHasPrevious)
        renderPlayback()
    }

    private fun renderSearch(state: StreamingSearchState) {
        if (binding.results.adapter !== trackAdapter) binding.results.adapter = trackAdapter
        submitTracks(state.tracks, if (state.phase == StreamingSearchPhase.RESULTS)
            "search:${state.videoOnly}:${state.query}" else null)
        val ready = state.phase == StreamingSearchPhase.RESULTS
        val idle = state.phase == StreamingSearchPhase.IDLE
        binding.results.isVisible = ready
        binding.stateContainer.isVisible = !ready
        binding.loading.isVisible = state.phase == StreamingSearchPhase.LOADING
        binding.stateIcon.isVisible = state.phase != StreamingSearchPhase.LOADING
        binding.stateIcon.setImageResource(when (state.phase) {
            StreamingSearchPhase.IDLE -> R.drawable.ic_library_music
            StreamingSearchPhase.ERROR -> R.drawable.ic_music_note_off
            else -> R.drawable.ic_search
        })
        binding.retrySearch.isVisible = state.phase == StreamingSearchPhase.ERROR
        binding.stateAction.isVisible = state.phase == StreamingSearchPhase.EMPTY
        binding.stateAction.setText(R.string.streaming_edit_search)
        binding.stateAction.setIconResource(R.drawable.ic_search)
        // The query already labels this list. Repeating it above the rows wastes space and
        // exposes two text layers when the full-height canvas scrolls behind the header.
        binding.resultsHeader.isVisible = false
        binding.resultsTitle.isVisible = true
        binding.resultsTitle.text = getString(R.string.streaming_results_for, state.query)
        binding.resultsSummary.isVisible = true
        binding.resultsSummary.text = resources.getQuantityString(
            R.plurals.streaming_discovery_song_count, state.tracks.size, state.tracks.size)
        renderPageFooter(state.nextPageToken != null, state.loadingMore, state.pageFailure != null)
        binding.moods.isVisible = idle
        val (title, message) = when (state.phase) {
            StreamingSearchPhase.IDLE -> R.string.retro_yt_home_search to 0
            StreamingSearchPhase.LOADING -> R.string.streaming_loading to 0
            StreamingSearchPhase.EMPTY -> R.string.streaming_empty_title to R.string.streaming_empty_message
            StreamingSearchPhase.ERROR -> R.string.streaming_error_title to when (state.failure) {
                StreamingFailure.NETWORK -> R.string.streaming_error_network
                StreamingFailure.BLOCKED -> R.string.streaming_error_blocked
                StreamingFailure.UNAVAILABLE -> R.string.streaming_error_unavailable
                StreamingFailure.UNSUPPORTED -> R.string.streaming_error_unsupported
                else -> R.string.streaming_error_message
            }
            StreamingSearchPhase.RESULTS -> 0 to 0
        }
        if (title != 0) binding.stateTitle.setText(title)
        binding.stateMessage.isVisible = message != 0
        if (message != 0) binding.stateMessage.setText(message)
        val history = library.state.value.searchHistory.take(6)
        binding.historyLabel.isVisible = idle && history.isNotEmpty()
        binding.searchHistory.isVisible = idle && history.isNotEmpty()
        if (historyKey != history) {
            historyKey = history
            binding.searchHistory.removeAllViews()
            history.forEach { query ->
                binding.searchHistory.addView(Chip(requireContext()).apply {
                    text = query
                    maxWidth = (260 * resources.displayMetrics.density).toInt()
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    ensureAccessibleTouchTarget((48 * resources.displayMetrics.density).toInt())
                    isCloseIconVisible = true
                    closeIconContentDescription = getString(R.string.streaming_remove_search, query)
                    setOnClickListener { searchSuggestion(query) }
                    setOnCloseIconClickListener { mutateLibrary { library.removeSearch(query) } }
                })
            }
        }
        val recent = library.state.value.recentlyPlayed.take(3).map { it.track }
        binding.recentHeader.isVisible = idle && recent.isNotEmpty()
        binding.discoveryRecent.isVisible = idle && recent.isNotEmpty()
        recentAdapter.submitList(recent)
        renderPlayback()
    }

    private fun renderLibrary() {
        val snapshot = library.state.value
        val playlist = snapshot.playlists.firstOrNull { it.id == collection }
        if (snapshot.isLoaded && collection !in listOf(COLLECTION_RECENT, COLLECTION_FAVORITES, COLLECTION_PLAYLISTS) && playlist == null) {
            collection = COLLECTION_PLAYLISTS
            viewModel.collection = collection
        }
        val tracks = when (collection) {
            COLLECTION_FAVORITES -> snapshot.favorites
            COLLECTION_RECENT -> snapshot.recentlyPlayed.map { it.track }
            else -> {
                playlist?.let { viewModel.openLocalPlaylist(it) }
                viewModel.playlist.value.takeIf { it.id == collection }?.tracks ?: playlist?.tracks.orEmpty()
            }
        }
        val playlists = collection == COLLECTION_PLAYLISTS
        val hasContent = if (playlists) snapshot.playlists.isNotEmpty() else tracks.isNotEmpty()
        binding.resultsHeader.isVisible = true
        binding.resultsTitle.isVisible = true
        binding.resultsTitle.text = when (collection) {
            COLLECTION_FAVORITES -> getString(R.string.streaming_favorites)
            COLLECTION_RECENT -> getString(R.string.streaming_recent)
            COLLECTION_PLAYLISTS -> getString(R.string.streaming_playlists)
            else -> playlist?.name.orEmpty()
        }
        binding.resultsSummary.isVisible = snapshot.isLoaded
        val count = if (playlists) snapshot.playlists.size else playlist?.trackCount ?: tracks.size
        binding.resultsSummary.text = resources.getQuantityString(
            if (playlists) R.plurals.streaming_discovery_playlist_count else R.plurals.streaming_discovery_song_count,
            count, count)
        if (playlist != null && playlist.trackCount > tracks.size) {
            binding.resultsSummary.text = resources.getQuantityString(
                R.plurals.retro_yt_home_loaded_song_count, playlist.trackCount, tracks.size, playlist.trackCount)
        }
        if (playlists) {
            if (binding.results.adapter !== playlistAdapter) binding.results.adapter = playlistAdapter
            playlistAdapter.submitList(snapshot.playlists)
            binding.collectionAction.setIconResource(R.drawable.ic_playlist_add)
            binding.collectionAction.setText(R.string.streaming_create)
            binding.collectionAction.contentDescription = getString(R.string.streaming_create_playlist)
        } else {
            if (binding.results.adapter !== trackAdapter) binding.results.adapter = trackAdapter
            val page = viewModel.playlist.value.takeIf { it.id == collection }
            submitTracks(tracks, if (page?.loading != true) "$collection:${page?.offset ?: 0}" else null)
            binding.collectionAction.setIconResource(when (collection) {
                COLLECTION_FAVORITES -> R.drawable.ic_play_arrow
                COLLECTION_RECENT -> R.drawable.ic_delete
                else -> R.drawable.ic_more_vert
            })
            binding.collectionAction.setText(when (collection) {
                COLLECTION_FAVORITES -> R.string.streaming_play_all
                COLLECTION_RECENT -> R.string.streaming_clear_short
                else -> R.string.streaming_options
            })
            binding.collectionAction.contentDescription = getString(when (collection) {
                COLLECTION_FAVORITES -> R.string.streaming_play
                COLLECTION_RECENT -> R.string.streaming_clear_history
                else -> R.string.streaming_collection_actions
            })
        }
        binding.collectionAction.isEnabled = snapshot.isLoaded && (playlists || playlist != null || tracks.isNotEmpty())
        binding.results.isVisible = hasContent
        binding.stateContainer.isVisible = !hasContent
        binding.loading.isVisible = !snapshot.isLoaded && !libraryLoadFailed
        binding.retrySearch.isVisible = !snapshot.isLoaded && libraryLoadFailed
        binding.stateIcon.isVisible = snapshot.isLoaded || libraryLoadFailed
        binding.stateIcon.setImageResource(when {
            libraryLoadFailed -> R.drawable.ic_music_note_off
            collection == COLLECTION_FAVORITES -> R.drawable.ic_favorite_border
            collection == COLLECTION_RECENT -> R.drawable.ic_history
            else -> R.drawable.ic_queue_music
        })
        binding.stateAction.isVisible = snapshot.isLoaded && !hasContent
        binding.stateAction.setText(if (playlists) R.string.streaming_create_playlist else R.string.streaming_browse_music)
        binding.stateAction.setIconResource(if (playlists) R.drawable.ic_playlist_add else R.drawable.ic_search)
        binding.moods.isVisible = false
        binding.historyLabel.isVisible = false
        binding.searchHistory.isVisible = false
        binding.recentHeader.isVisible = false
        binding.discoveryRecent.isVisible = false
        binding.stateTitle.setText(when {
            snapshot.isLoaded -> when (collection) {
                COLLECTION_FAVORITES -> R.string.streaming_favorites_empty_title
                COLLECTION_RECENT -> R.string.streaming_history_empty_title
                COLLECTION_PLAYLISTS -> R.string.streaming_playlists_empty_title
                else -> R.string.streaming_playlist_empty_title
            }
            libraryLoadFailed -> R.string.streaming_library_load_error
            else -> R.string.streaming_library_loading
        })
        binding.stateMessage.isVisible = snapshot.isLoaded
        binding.stateMessage.setText(when (collection) {
            COLLECTION_FAVORITES -> R.string.streaming_favorites_empty
            COLLECTION_RECENT -> R.string.streaming_history_empty
            COLLECTION_PLAYLISTS -> R.string.streaming_playlists_empty_action
            else -> R.string.streaming_playlist_empty
        })
        val localPage = viewModel.playlist.value.takeIf { it.id == collection }
        if (localPage != null) {
            binding.loading.isVisible = localPage.loading && !hasContent
            binding.stateTitle.setText(if (localPage.failed) R.string.streaming_library_load_error
                else if (localPage.loading) R.string.retro_yt_home_loading_more else R.string.streaming_playlist_empty_title)
            binding.stateMessage.isVisible = !localPage.loading && !localPage.failed
            binding.retrySearch.isVisible = localPage.failed && !hasContent
        }
        renderPageFooter(localPage?.nextOffset != null, localPage?.loading == true && hasContent,
            localPage?.failed == true && hasContent, localPage?.previousOffset != null)
        renderPlayback()
    }

    private fun renderPlayback() {
        if (_binding == null) return
        val player = session.controller.value
        val currentId = player?.currentMediaItem?.mediaId
        val isPlaying = player?.isPlaying == true
        trackAdapter.setPlayback(currentId, isPlaying)
        recentAdapter.setPlayback(currentId, isPlaying)
    }

    private fun submitTracks(tracks: List<StreamingTrack>, pageKey: String?) {
        val resetScroll = pageKey != null && renderedTrackPage != pageKey
        if (pageKey != null) renderedTrackPage = pageKey
        trackAdapter.submitList(tracks) {
            if (resetScroll && renderedTrackPage == pageKey) {
                val saved = if (pageKey?.startsWith("search:") == true) viewModel.searchScrollState else null
                val results = _binding?.results ?: return@submitList
                if (saved != null) {
                    // Header visibility changes first need to settle the canvas padding.
                    // Restoring against the library padding shifts the same row on return.
                    results.doOnPreDraw {
                        if (_binding?.results === results && renderedTrackPage == pageKey &&
                            !showingLibrary && !showingHome && !isAlbumOpen()) {
                            headerInsets?.update()
                            results.layoutManager?.onRestoreInstanceState(saved)
                        }
                    }
                } else results.doOnPreDraw {
                    if (_binding?.results === results && renderedTrackPage == pageKey &&
                        results.adapter === trackAdapter) {
                        headerInsets?.update()
                        (results.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                    }
                }
            }
        }
    }

    private fun rememberSearchPosition() {
        if (_binding != null && !showingLibrary && !showingHome && !isAlbumOpen()) {
            viewModel.searchScrollState = binding.results.layoutManager?.onSaveInstanceState()
            // A playlist adapter can replace this list without submitting another track
            // page. Returning to the same query must still restore its saved position.
            renderedTrackPage = null
        }
    }

    private fun focusSearch() {
        binding.searchQuery.requestFocus()
        binding.searchQuery.selectAll()
        context?.getSystemService<InputMethodManager>()?.showSoftInput(binding.searchQuery, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun searchSuggestion(query: String) {
        viewModel.closeAlbum()
        showingLibrary = false
        viewModel.showingLibrary = false
        binding.sections.getTabAt(0)?.select()
        showingHome = false
        viewModel.showingHome = false
        binding.searchQuery.setText(query)
        viewModel.search(query, immediate = true)
        hideKeyboard()
        render()
    }

    private fun play(tracks: List<StreamingTrack>, index: Int) {
        playTracks(tracks, index, video = false)
    }

    private fun playTracks(tracks: List<StreamingTrack>, index: Int, video: Boolean) {
        if (jam.state.value.role == JamRole.GUEST) {
            tracks.getOrNull(index)?.let(jam::add)
            JamSheet.show(parentFragmentManager)
            return
        }
        // Search results are alternative matches, rather than a preselected listening queue.
        val isSearch = !showingLibrary && !showingHome && !isAlbumOpen()
        val sourceTracks = if (isSearch) tracks.getOrNull(index)?.let(::listOf) ?: return else tracks
        val sourceIndex = if (isSearch) 0 else index
        val window = streamingQueueWindow(sourceTracks, sourceIndex, StreamingLibraryLimits.QUEUE) ?: return
        hideKeyboard()
        val windowEnd = sourceIndex - window.selectedIndex + window.items.size
        val feed = when {
            showingLibrary && collection == COLLECTION_ACCOUNT_TRACKS -> {
                val account = viewModel.accountState.value
                val playlist = account.selectedPlaylist
                playlist?.let { viewModel.accountQueueFeedAfterTrack(it.id, window.items.last().id,
                    sourceIndex = windowEnd - 1) }
            }
            showingLibrary && viewModel.playlist.value.id == collection -> {
                val page = viewModel.playlist.value
                val next = if (windowEnd < sourceTracks.size) page.offset + windowEnd else page.nextOffset
                next?.let { StreamingQueueFeed(collection, StreamingQueueFeedSource.LOCAL, nextOffset = it) }
            }
            else -> null
        }
        if (feed == null && window.items.size < sourceTracks.size) Toast.makeText(requireContext(),
            getString(R.string.streaming_queue_window, window.items.size), Toast.LENGTH_LONG).show()
        if (isAlbumOpen()) session.setShuffleMode(StreamingShuffleMode.OFF)
        session.playQueueWithFeed(window.items, window.selectedIndex, feed, video)
        StreamingPlayerSheet.show(parentFragmentManager, openVideo = video)
    }

    private fun playVideo(tracks: List<StreamingTrack>, index: Int) {
        tracks.getOrNull(index)?.let(::watchVideo)
    }

    private fun watchVideo(track: StreamingTrack) {
        if (jam.state.value.role == JamRole.GUEST) {
            jam.add(track)
            JamSheet.show(parentFragmentManager)
            return
        }
        session.connect()
        viewLifecycleOwner.lifecycleScope.launch {
            val ready = withTimeoutOrNull(8_000L) {
                session.controller.filterNotNull().first()
                session.revision.first {
                    session.controller.value?.sessionExtras?.getBoolean(
                        code.name.monkey.retromusic.streaming.StreamingSessionCommands.KEY_QUEUE_READY) == true
                }
                if (session.controller.value?.sessionExtras?.getBoolean(
                    code.name.monkey.retromusic.streaming.StreamingSessionCommands.KEY_QUEUE_HELD) == true) {
                    session.resumePlayback()
                    session.revision.first { session.controller.value?.mediaItemCount?.let { it > 0 } == true }
                }
                true
            }
            if (_binding != null) {
                if (ready == true) showVideoActions(track) else showMessage(R.string.streaming_library_error)
            }
        }
    }

    private fun showVideoActions(track: StreamingTrack) {
        val player = session.controller.value
        if (player?.currentMediaItem?.toLibraryTrack()?.id == track.id) {
            session.setVideoEnabled(true)
            StreamingPlayerSheet.show(parentFragmentManager, openVideo = true)
            return
        }
        if (player == null) return
        if (player.mediaItemCount == 0) {
            playTracks(listOf(track), 0, video = true)
            return
        }
        dialog?.dismiss()
        dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(track.title)
            .setItems(arrayOf(getString(R.string.retro_yt_video_play_now),
                getString(R.string.streaming_play_next))) { _, choice ->
                session.withController { current ->
                    if (current.mediaItemCount >= StreamingLibraryLimits.QUEUE) {
                        showMessage(R.string.streaming_queue_full)
                        return@withController
                    }
                    val position = (current.currentMediaItemIndex + 1).coerceIn(0, current.mediaItemCount)
                    val item = track.toMediaItem().buildUpon().setRequestMetadata(
                        MediaItem.RequestMetadata.Builder().setExtras(Bundle().apply {
                            putBoolean(StreamingPlaybackService.PLAY_NEXT_REQUEST, true)
                            if (choice == 0) putBoolean(code.name.monkey.retromusic.streaming.StreamingSessionCommands.KEY_VIDEO_ENABLED, true)
                        }).build()).build()
                    current.addMediaItem(position, item)
                    if (choice == 0) {
                        current.seekTo(position, 0L)
                        current.prepare()
                        current.play()
                        StreamingPlayerSheet.show(parentFragmentManager, openVideo = true)
                    } else showMessage(R.string.streaming_added_to_queue)
                }
            }.show()
    }

    private fun playRandomRadio() {
        val tracks = viewModel.home.value.quickPicks.ifEmpty { viewModel.home.value.tracks }
        if (tracks.isEmpty()) {
            showMessage(R.string.retro_yt_home_random_empty)
            return
        }
        playRadioSeed(tracks.random())
    }

    private fun playRadioSeed(track: StreamingTrack) {
        if (jam.state.value.role == JamRole.GUEST) {
            jam.add(track)
            JamSheet.show(parentFragmentManager)
            return
        }
        hideKeyboard()
        session.setShuffleMode(StreamingShuffleMode.OFF)
        session.playQueueWithFeed(listOf(track), 0, null)
        StreamingPlayerSheet.show(parentFragmentManager)
    }

    private fun showTrackActions(track: StreamingTrack) {
        val favorite = library.state.value.favorites.any { it.id == track.id }
        val labels = mutableListOf(
            getString(R.string.streaming_play_next), getString(R.string.streaming_add_queue),
            getString(if (favorite) R.string.streaming_remove_favorite else R.string.streaming_add_favorite),
            getString(R.string.streaming_add_playlist), getString(R.string.retro_yt_player_download),
            getString(R.string.streaming_watch_video)
        )
        // Capture the visible collection now; changing sections must never retarget this menu.
        val playlistId = collection.takeIf { showingLibrary }
            ?.takeIf { id -> library.state.value.playlists.any {
                it.id == id && it.remoteImport?.complete != false &&
                    (viewModel.playlist.value.takeIf { page -> page.id == id }?.tracks
                        ?: it.tracks).any { member -> member.id == track.id }
            } }
        if (playlistId != null) labels += getString(R.string.streaming_remove_playlist_track)
        val jamAction = if (jam.state.value.role == JamRole.HOST) labels.size else -1
        if (jamAction >= 0) labels += getString(R.string.jam_add)
        if (jam.state.value.role == JamRole.GUEST) {
            labels[0] = getString(R.string.jam_add)
            labels[1] = getString(R.string.jam_queue)
        }
        dialog?.dismiss()
        val guestCannotAdd = jam.state.value.role == JamRole.GUEST && !jam.state.value.canAdd
        val visibleActions = labels.indices.filterNot { guestCannotAdd && it == 0 }
        dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(track.title)
            .setItems(visibleActions.map { labels[it] }.toTypedArray()) { _, selected ->
                val which = visibleActions[selected]
                if (which == jamAction || (jam.state.value.role == JamRole.GUEST && which == 0)) {
                    jam.add(track)
                    JamSheet.show(parentFragmentManager)
                    return@setItems
                }
                if (jam.state.value.role == JamRole.GUEST && which == 1) {
                    JamSheet.show(parentFragmentManager)
                    return@setItems
                }
                when (which) {
                    0, 1 -> session.withController { player ->
                        if (player.mediaItemCount >= StreamingLibraryLimits.QUEUE) showMessage(R.string.streaming_queue_full)
                        else {
                            val position = if (which == 0 && player.mediaItemCount > 0)
                                (player.currentMediaItemIndex + 1).coerceAtMost(player.mediaItemCount) else player.mediaItemCount
                            val item = track.toMediaItem()
                            val queued = if (which == 0) item.buildUpon().setRequestMetadata(
                                MediaItem.RequestMetadata.Builder().setExtras(Bundle().apply {
                                    putBoolean(StreamingPlaybackService.PLAY_NEXT_REQUEST, true)
                                }).build()).build() else item
                            player.addMediaItem(position, queued)
                            showMessage(R.string.streaming_added_to_queue)
                        }
                    }
                    2 -> {
                        val write = favorites.toggle(track)
                        mutateLibrary {
                        write.await()
                        val accountKey = viewModel.accountState.value.accountKey
                        val pending = library.state.value.favoriteChange(track.id, accountKey)
                        if (accountKey == null) showMessage(if (library.state.value.favorites.any { it.id == track.id })
                            R.string.retro_yt_saved_on_device else R.string.retro_yt_removed_on_device)
                        else showMessage(when {
                            pending?.failure != null -> R.string.streaming_favorite_sync_failed
                            pending != null -> R.string.streaming_favorite_pending
                            else -> R.string.streaming_favorite_synced
                        })
                    }
                    }
                    3 -> StreamingLibraryDialogs.choosePlaylist(this, library, track)
                    4 -> StreamingDownloadDialogs.choose(this, track, downloads)
                    5 -> watchVideo(track)
                    6 -> if (playlistId != null) mutateLibrary { library.removeFromPlaylist(playlistId, track.id) }
                }
            }.show()
    }

    private fun openPlaylist(playlist: StreamingPlaylist) {
        viewModel.openLocalPlaylist(playlist)
        selectCollection(playlist.id)
    }

    private fun showCollectionActions() {
        if (collection in listOf(COLLECTION_ACCOUNT, COLLECTION_ACCOUNT_TRACKS) &&
            viewModel.accountState.value.importProgress?.running == true) {
            viewModel.cancelAccountImport()
            return
        }
        if (collection == COLLECTION_ACCOUNT) {
            viewModel.refreshAccount()
            return
        }
        if (collection == COLLECTION_ACCOUNT_TRACKS) {
            val state = viewModel.accountState.value
            state.selectedPlaylist?.let { selected ->
                val saved = library.state.value.playlists.firstOrNull {
                    it.remoteImport?.remotePlaylistId == selected.id && it.remoteImport.accountKey == state.accountKey
                }
                if (saved == null) viewModel.saveAccountPlaylist(selected)
                else dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(accountPlaylistTitle(selected))
                    .setItems(arrayOf(getString(if (saved.remoteImport?.complete == true)
                        R.string.streaming_save else R.string.import_resume), getString(R.string.import_restart))) { _, choice ->
                        viewModel.saveAccountPlaylist(selected, restart = choice == 1)
                    }.show()
            }
            return
        }
        val playlist = library.state.value.playlists.firstOrNull { it.id == collection }
        when {
            collection == COLLECTION_PLAYLISTS -> StreamingLibraryDialogs.editPlaylist(this, library)
            collection == COLLECTION_RECENT -> {
                dialog = MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.streaming_clear_history).setMessage(R.string.streaming_clear_history_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.streaming_clear) { _, _ -> mutateLibrary { library.clearHistory() } }.show()
            }
            playlist != null -> {
                dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(playlist.name)
                    .setItems(arrayOf(getString(R.string.streaming_play), getString(R.string.streaming_rename_playlist), getString(R.string.streaming_delete_playlist))) { _, which ->
                        when (which) {
                            0 -> play(viewModel.playlist.value.takeIf { it.id == playlist.id }?.tracks
                                ?: playlist.tracks, 0)
                            1 -> StreamingLibraryDialogs.editPlaylist(this, library, playlist)
                            2 -> confirmDelete(playlist)
                        }
                    }.show()
            }
            else -> play(library.state.value.favorites, 0)
        }
    }

    private fun confirmDelete(playlist: StreamingPlaylist) {
        dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.streaming_delete_playlist)
            .setMessage(getString(R.string.streaming_delete_playlist_message, playlist.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.streaming_delete) { _, _ -> mutateLibrary { library.deletePlaylist(playlist.id) } }.show()
    }

    private fun loadLibrary() {
        libraryLoadFailed = false
        render()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                library.load()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                libraryLoadFailed = true
                render()
            }
        }
    }

    private fun mutateLibrary(action: suspend () -> Any?) {
        viewLifecycleOwner.lifecycleScope.launch {
            try { action() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (_binding != null) showMessage(R.string.streaming_library_error) }
        }
    }

    private fun showMessage(message: Int) { _binding?.let { Snackbar.make(it.root, message, Snackbar.LENGTH_SHORT).show() } }
    private fun hideKeyboard() {
        context?.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(view?.windowToken, 0)
        _binding?.searchQuery?.clearFocus()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_LIBRARY, showingLibrary)
        outState.putBoolean(KEY_HOME, showingHome)
        outState.putLong(KEY_AUTHORIZATION, launchedAuthorization)
        outState.putString(KEY_COLLECTION, collection)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroyView() {
        rememberSearchPosition()
        headerInsets?.detach()
        headerInsets = null
        dialog?.dismiss()
        dialog = null
        binding.results.adapter = null
        binding.discoveryRecent.adapter = null
        with(binding.homeScreen) {
            homeRecents.adapter = null
            homeFavorites.adapter = null
            homeExplore.adapter = null
            homeQuickPicks.adapter = null
            homeForgotten.adapter = null
            homeVideos.adapter = null
            homeAlbums.adapter = null
            homePlaylists.adapter = null
            homeAccountPlaylists.adapter = null
            artworkRequests.clear(homeContinueArtwork)
        }
        artworkRequests.clear(binding.albumArtwork)
        albumArtworkKey = null
        continueArtworkKey = null
        _binding = null
        historyKey = emptyList()
        renderedTrackPage = null
        super.onDestroyView()
    }
    companion object {
        private const val COLLECTION_RECENT = "recent"
        private const val COLLECTION_FAVORITES = "favorites"
        private const val COLLECTION_PLAYLISTS = "playlists"
        private const val COLLECTION_ACCOUNT = "account"
        private const val COLLECTION_ACCOUNT_TRACKS = "account_tracks"
        private const val KEY_LIBRARY = "streaming_library"
        private const val KEY_HOME = "retro_yt_home"
        private const val KEY_AUTHORIZATION = "retro_yt_authorization"
        private const val KEY_COLLECTION = "streaming_collection"
        const val ARG_SECTION = "section"
        const val SECTION_HOME = "home"
        const val SECTION_SEARCH = "search"
        const val SECTION_LIBRARY = "library"
    }
}
