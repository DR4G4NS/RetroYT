package code.name.monkey.retromusic.fragments.streaming

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.TooltipCompat
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.SheetStreamingPlayerBinding
import code.name.monkey.retromusic.extensions.accentColor
import code.name.monkey.retromusic.extensions.accentOutlineColor
import code.name.monkey.retromusic.extensions.addAccentColor
import code.name.monkey.retromusic.glide.streaming.StreamingPlayerColors
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import code.name.monkey.retromusic.glide.streaming.loadPlayerArtwork
import code.name.monkey.retromusic.glide.streaming.streamingContrastBackground
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingQuality
import code.name.monkey.retromusic.streaming.StreamingSessionCommands
import code.name.monkey.retromusic.streaming.StreamingSessionViewModel
import code.name.monkey.retromusic.streaming.StreamingShuffleMode
import code.name.monkey.retromusic.streaming.StreamingUrls
import code.name.monkey.retromusic.util.StreamingTypography
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.theme.LiquidGlass
import code.name.monkey.retromusic.streaming.account.GmsCoreCompanion
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadDialogs
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadsRepository
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadsSheet
import code.name.monkey.retromusic.streaming.lyrics.StreamingLyricsViewModel
import code.name.monkey.retromusic.streaming.toLibraryTrack
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel

/** Full native player, shared with the persistent activity mini-player and media notification. */
class StreamingPlayerSheet : BottomSheetDialogFragment() {
    private val session: StreamingSessionViewModel by activityViewModel()
    private val favorites: code.name.monkey.retromusic.streaming.StreamingFavoritesViewModel by activityViewModel()
    private val library: StreamingLibraryRepository by inject()
    private val downloads: StreamingDownloadsRepository by inject()
    private val account: GmsCoreCompanion by inject()
    private val lyricsModel: StreamingLyricsViewModel by viewModel()
    private var _binding: SheetStreamingPlayerBinding? = null
    private val binding get() = _binding!!
    private val player: MediaController? get() = session.controller.value
    private var artworkKey: String? = null
    private var adaptive: Boolean? = null
    private var artworkRequests: RequestManager? = null
    private var displayedSecond = Long.MIN_VALUE
    private var displayedDuration = Long.MIN_VALUE
    private var draggingSeek = false
    private var seekIdentity: Pair<String, Int>? = null
    private var optionsDialog: androidx.appcompat.app.AlertDialog? = null
    private var selectedPage = 0
    private var openVideoOnReady = false
    private var playerAccent: Int? = null
    private var playerBackground: Drawable? = null
    private var navigationSurface: Int? = null
    private val tooltips = mutableMapOf<Int, String>()
    private var fullscreenVideo = false
    private var movie: LocalVideoControls? = null
    private var localMode = false
    private var restoreMovieFullscreen = false
    private var restoredPage = false
    private var lastLocalId: String? = null
    private var barsToRestore = 0
    private val fullscreenBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = setFullscreenVideo(false)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        BottomSheetDialog(requireContext(), theme).apply {
            onBackPressedDispatcher.addCallback(this@StreamingPlayerSheet, fullscreenBack)
            setOnShowListener {
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
                behavior.isDraggable = false
                findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.updateLayoutParams { height = ViewGroup.LayoutParams.MATCH_PARENT }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetStreamingPlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        LiquidGlass.applyContent(binding.root, translucent = true)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                session.jam.state.collect { state ->
                    if (state.role == code.name.monkey.retromusic.streaming.jam.JamRole.GUEST &&
                        !parentFragmentManager.isStateSaved) {
                        code.name.monkey.retromusic.streaming.jam.JamSheet.show(parentFragmentManager)
                        dismiss()
                    }
                }
            }
        }
        selectedPage = if (openVideoOnReady) 2 else
            savedInstanceState?.getInt("playerPage")?.coerceIn(0, 2)
                ?: if (arguments?.getBoolean("openVideo") == true || session.videoEnabled.value) 2 else 0
        restoredPage = savedInstanceState != null && !openVideoOnReady
        openVideoOnReady = false
        artworkRequests = Glide.with(this)
        StreamingTypography.configure(binding.title, binding.artist)
        binding.toolbar.setNavigationOnClickListener { dismiss() }
        binding.toolbar.menu.add(R.string.jam_title).setOnMenuItemClickListener {
            code.name.monkey.retromusic.streaming.jam.JamSheet.show(parentFragmentManager)
            true
        }
        binding.download.setOnClickListener {
            player?.currentMediaItem?.toLibraryTrack(player?.duration ?: 0L)?.let {
                StreamingDownloadDialogs.choose(this, it, downloads)
            }
        }
        binding.downloads.setOnClickListener {
            if (!parentFragmentManager.isStateSaved &&
                parentFragmentManager.findFragmentByTag(StreamingDownloadsSheet.TAG) == null) {
                StreamingDownloadsSheet().show(parentFragmentManager, StreamingDownloadsSheet.TAG)
            }
        }
        if (resources.configuration.fontScale >= 1.3f || resources.configuration.screenWidthDp <= 340) {
            // Keep the primary label readable at large font sizes; the secondary
            // action retains a full touch target, accessible name and tooltip.
            binding.downloads.text = ""
            binding.downloads.updateLayoutParams<LinearLayout.LayoutParams> {
                width = (56 * resources.displayMetrics.density).toInt()
                weight = 0f
            }
        }
        tooltip(binding.downloads, getString(R.string.retro_yt_player_downloads_action))
        binding.toolbar.menu.add(R.string.equalizer).setOnMenuItemClickListener {
            RetroEqualizerDialog().show(childFragmentManager, "retro_equalizer")
            true
        }
        binding.toolbar.menu.add(R.string.streaming_share).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            setOnMenuItemClickListener {
                shareCurrentTrack()
                true
            }
        }
        setupVideo()
        setupPages()
        LiquidGlass.installPane(binding.tools, 28f)
        binding.content.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && !fullscreenVideo && selectedPage == 0) sizeArtwork()
        }
        ViewCompat.setAccessibilityHeading(binding.title, true)
        // Extend the footer material through the gesture area; padding the whole root
        // leaves a separate strip below the actions on edge-to-edge phones.
        val footerPadding = binding.downloadActions.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout())
            val gestures = insets.getInsets(WindowInsetsCompat.Type.systemGestures())
            root.updatePadding(left = safe.left, right = safe.right)
            val bottom = maxOf(safe.bottom, gestures.bottom)
            binding.downloadActions.updatePadding(bottom = footerPadding + bottom)
            binding.fullscreenContainer.updatePadding(bottom = bottom)
            movie?.setBottomInset(bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
        if (savedInstanceState?.getBoolean("fullscreenVideo") == true && selectedPage == 2) {
            restoreMovieFullscreen = savedInstanceState.getBoolean("localMovie")
            if (!restoreMovieFullscreen) setFullscreenVideo(true)
        }
        binding.playPause.accentColor()
        binding.buffering.accentColor()
        binding.seek.addAccentColor()
        listOf(binding.previous, binding.next, binding.shuffle, binding.repeat, binding.favorite,
            binding.addPlaylist, binding.quality, binding.queue, binding.timer, binding.retry).forEach { it.accentOutlineColor() }
        val foreground = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface)
        if (PreferenceUtil.isLiquidGlass) {
            // At maximum clarity a bright row in the underlying window can cross the artist.
            // Separate the glyphs from that row without adding opacity to the glass.
            val density = resources.displayMetrics.density
            val dark = ColorUtils.calculateLuminance(foreground) > .5
            val shadow = ColorUtils.setAlphaComponent(if (dark) Color.BLACK else Color.WHITE, 218)
            listOf(binding.title, binding.artist, binding.elapsed, binding.duration,
                binding.localVideo.videoTitle, binding.localVideo.videoDetails,
                binding.localVideo.videoElapsed, binding.localVideo.videoDuration).forEach {
                it.setTextColor(foreground)
                it.setShadowLayer(2f * density, 0f, .5f * density, shadow)
            }
        }
        listOf(binding.previous, binding.next, binding.addPlaylist, binding.queue).forEach {
            it.iconTint = ColorStateList.valueOf(foreground)
        }
        binding.playPause.setOnClickListener {
            val current = player
            if (current?.playWhenReady == true && current.playbackState != Player.STATE_ENDED &&
                current.playerError == null)
                current.pause()
            else session.resumePlayback()
        }
        binding.previous.setOnClickListener { player?.seekToPreviousMediaItem() }
        binding.next.setOnClickListener { player?.seekToNextMediaItem() }
        binding.shuffle.setOnClickListener { session.cycleShuffleMode() }
        binding.repeat.setOnClickListener {
            player?.let { it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            } }
        }
        binding.favorite.setOnClickListener {
            val track = player?.currentMediaItem?.toLibraryTrack(player?.duration ?: 0L) ?: return@setOnClickListener
            val write = favorites.toggle(track)
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    write.await()
                    showMessage(if (library.state.value.isFavorite(track.id))
                        R.string.retro_yt_saved_on_device else R.string.retro_yt_removed_on_device)
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { showMessage(R.string.streaming_library_error) }
            }
        }
        binding.favoriteSync.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                try { library.syncFavorites() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { showMessage(R.string.streaming_favorite_sync_failed) }
            }
        }
        binding.queue.setOnClickListener { StreamingQueueSheet.show(parentFragmentManager) }
        binding.addPlaylist.setOnClickListener {
            player?.currentMediaItem?.toLibraryTrack(player?.duration ?: 0L)?.let {
                StreamingLibraryDialogs.choosePlaylist(this, library, it)
            }
        }
        binding.quality.setOnClickListener { showQuality() }
        binding.timer.setOnClickListener { showTimer() }
        binding.retry.setOnClickListener {
            val current = player
            when {
                current == null || session.connectionError.value -> session.connect()
                current.playerError != null -> session.resumePlayback()
                selectedPage == 2 && current.sessionExtras.getBoolean(StreamingSessionCommands.KEY_VIDEO_FAILED) ->
                    session.setVideoEnabled(true)
                current.sessionExtras.getBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_CHANGED) -> Unit
                current.sessionExtras.getBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_FAILED) ->
                    sendCommand(StreamingSessionCommands.RETRY_QUEUE_FEED, Bundle.EMPTY)
                else -> session.resumePlayback()
            }
        }
        setupSeek(binding.seek, binding.elapsed)
        setupSeek(binding.localVideo.videoSeek, binding.localVideo.videoElapsed)
        session.connect()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    session.revision.collectLatest {
                        renderPlayer()
                        // The sheet owns the only lyric/progress ticker; pause stops its wakeups.
                        while (shouldUpdateProgress()) {
                            delay(500L)
                            updateProgress()
                            renderTimer()
                        }
                    }
                }
                launch { library.state.collect { renderFavorite() } }
                launch { session.connectionError.collect { renderPlayer() } }
                launch { session.shuffleMode.collect { renderPlayer() } }
                launch { session.videoEnabled.collect { enabled ->
                    if (enabled && selectedPage == 0) binding.pages.getTabAt(2)?.select()
                    renderVideo()
                } }
                launch {
                    lyricsModel.state.collect { state ->
                        binding.lyrics.bind(state, { position ->
                            val current = player
                            val duration = current?.duration ?: C.TIME_UNSET
                            if (current != null && state.trackId != null &&
                                current.currentMediaItem?.mediaId == state.trackId &&
                                duration > 0L && duration != C.TIME_UNSET &&
                                current.isCurrentMediaItemSeekable && current.playerError == null
                            ) {
                                current.seekTo(position.coerceIn(0L, duration))
                                updateProgress()
                            }
                        }, lyricsModel::retry)
                        updateProgress()
                    }
                }
            }
        }
    }

    private fun setupPages() {
        stylePageTabs()
        binding.pages.addTab(binding.pages.newTab().setText(R.string.retro_yt_player_artwork))
        binding.pages.addTab(binding.pages.newTab().setText(R.string.retro_yt_player_lyrics))
        binding.pages.addTab(binding.pages.newTab().setText(R.string.retro_yt_player_video))
        binding.pages.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedPage = tab.position
                session.setVideoEnabled(selectedPage == 2)
                renderPage()
                // Switching to local lyrics while paused may produce no new player event.
                if (lastLocalId != null) renderPlayer()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (tab.position == 2) session.setVideoEnabled(true)
            }
        })
        binding.pages.getTabAt(selectedPage)?.select()
        renderPage()
    }

    private fun stylePageTabs() {
        val primary = accent()
        val foreground = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface)
        binding.pages.setSelectedTabIndicatorColor(primary)
        binding.pages.setTabTextColors(ColorUtils.setAlphaComponent(foreground, 190), primary)
    }

    private fun renderPage() {
        if (selectedPage != 2 && fullscreenVideo) setFullscreenVideo(false)
        sizeArtwork()
        binding.fullscreen.isVisible = selectedPage == 2
        binding.artwork.isVisible = selectedPage == 0
        binding.lyrics.isVisible = selectedPage == 1
        binding.video.isVisible = selectedPage == 2
        renderVideo()
        if (selectedPage == 1) binding.lyrics.updatePosition(player?.currentPosition ?: 0L)
    }

    private fun sizeArtwork() {
        binding.artworkPanel.updateLayoutParams<ConstraintLayout.LayoutParams> {
            dimensionRatio = if (selectedPage == 2) "16:9" else "1:1"
            val configuration = resources.configuration
            val landscape = configuration.screenWidthDp > configuration.screenHeightDp
            val coverSize = when {
                selectedPage == 2 -> 600
                landscape -> (configuration.screenHeightDp - 180).coerceIn(160, 240)
                configuration.screenWidthDp >= 600 -> 420
                selectedPage == 1 -> 340
                else -> {
                    // Reserve the tabs, track metadata and both action rows above the fixed transport.
                    val available = (binding.content.height / resources.displayMetrics.density)
                        .takeIf { it > 0 } ?: (configuration.screenHeightDp - 258f)
                    (available - 208f - 68f * configuration.fontScale.coerceAtLeast(1f))
                        .toInt().coerceIn(176, 340)
                }
            }
            matchConstraintMaxWidth = (coverSize * resources.displayMetrics.density).toInt()
        }
    }

    private fun renderVideo() {
        if (_binding == null) return
        val id = player?.currentMediaItem?.mediaId
        val localId = id?.takeIf { it.startsWith("content://") }
        if (id != null && (restoredPage || localId != lastLocalId)) {
            lastLocalId = localId
            val enter = localId != null && !restoredPage && selectedPage != 2
            restoredPage = false
            if (enter) {
                binding.pages.getTabAt(2)?.select()
                return
            }
        }
        val local = localId != null && selectedPage == 2
        if (localMode != local) {
            if (fullscreenVideo) setFullscreenVideo(false)
            localMode = local
            movie?.attach(local)
            binding.toolbar.isVisible = !local
            binding.content.isVisible = !local
            binding.downloadActions.isVisible = !local
            displayedSecond = Long.MIN_VALUE
            displayedDuration = Long.MIN_VALUE
        }
        binding.artwork.isVisible = selectedPage == 0 || (selectedPage == 2 && !session.videoEnabled.value)
        binding.video.isVisible = local || (selectedPage == 2 && session.videoEnabled.value)
        binding.video.player = if (binding.video.isVisible && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) player else null
        binding.fullscreen.isEnabled = binding.video.isVisible && player?.currentMediaItem != null
        if (local && restoreMovieFullscreen && binding.root.isAttachedToWindow) {
            restoreMovieFullscreen = false
            setFullscreenVideo(true)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun setupVideo() {
        // The platform video surface and Media3 controller remain attached to the same
        // session in both sizes. Audio never restarts when entering or leaving fullscreen.
        movie = LocalVideoControls(binding, { player }, ::setFullscreenVideo, ::dismiss, ::shareCurrentTrack)
        binding.video.setShowNextButton(false)
        binding.video.setShowPreviousButton(false)
        binding.video.setShowFastForwardButton(false)
        binding.video.setShowRewindButton(false)
        binding.video.setFullscreenButtonClickListener { setFullscreenVideo(it) }
        binding.fullscreen.setOnClickListener { setFullscreenVideo(true) }
        binding.exitFullscreen.setOnClickListener { setFullscreenVideo(false) }
        tooltip(binding.exitFullscreen, getString(R.string.retro_yt_player_exit_fullscreen))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun setFullscreenVideo(fullscreen: Boolean) {
        if (_binding == null || fullscreenVideo == fullscreen || (fullscreen && selectedPage != 2)) return
        fullscreenVideo = fullscreen
        fullscreenBack.isEnabled = fullscreen
        // Give the fullscreen callback ownership of Back, including Material's
        // predictive-back handler, before the sheet can be dismissed.
        isCancelable = !fullscreen
        if (localMode) {
            movie?.setFullscreen(fullscreen, dialog?.window?.findViewById(android.R.id.content))
            setImmersive(fullscreen)
            return
        }
        (binding.video.parent as? ViewGroup)?.removeView(binding.video)
        val target = if (fullscreen) binding.fullscreenContainer else binding.artworkPanel
        target.addView(binding.video, 0, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        binding.toolbar.isVisible = !fullscreen
        binding.content.isVisible = !fullscreen
        binding.downloadActions.isVisible = !fullscreen
        binding.fullscreenContainer.isVisible = fullscreen
        binding.video.setFullscreenButtonState(fullscreen)
        if (fullscreen) {
            binding.video.showController()
            binding.exitFullscreen.requestFocus()
            renderPlayer()
        } else binding.fullscreen.requestFocus()
    }

    private fun setImmersive(enabled: Boolean) {
        val window = dialog?.window ?: return
        val controller = WindowCompat.getInsetsController(window, binding.root)
        if (enabled) {
            val insets = ViewCompat.getRootWindowInsets(binding.root)
            barsToRestore = 0
            for (bar in listOf(WindowInsetsCompat.Type.navigationBars(), WindowInsetsCompat.Type.statusBars())) {
                if (insets?.isVisible(bar) != false) barsToRestore = barsToRestore or bar
            }
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else if (barsToRestore != 0) {
            controller.show(barsToRestore)
            barsToRestore = 0
        }
    }

    override fun onStart() {
        super.onStart()
        LiquidGlass.configureDialog(dialog?.window)
        // Glass configures the dialog at start. Restore the latest artwork tint when
        // returning from a download/quality dialog without decoding the cover again.
        playerBackground?.let { binding.root.background = it }
        updateNavigationSurface()
        viewLifecycleOwner.lifecycleScope.launch {
            try { library.syncFavorites() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { showMessage(R.string.streaming_favorite_sync_failed) }
        }
        if (selectedPage == 2) session.setVideoEnabled(true)
        renderVideo()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
            isDraggable = false
        }
    }

    private fun setupSeek(seek: Slider, elapsed: TextView) {
        seek.setLabelFormatter { ratio ->
            time((ratio * (player?.duration ?: 0L).coerceAtLeast(0L)).toLong())
        }
        seek.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                draggingSeek = true
                seekIdentity = player?.let(::identity)
            }
            override fun onStopTrackingTouch(slider: Slider) {
                val expected = seekIdentity
                displayedSecond = Long.MIN_VALUE
                draggingSeek = false
                seekIdentity = null
                if (expected != null) commitSeek(slider.value, expected)
                updateProgress()
            }
        })
        seek.addOnChangeListener { _, ratio, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val current = player ?: return@addOnChangeListener
            if (draggingSeek && seekIdentity != identity(current)) return@addOnChangeListener
            if (!draggingSeek) commitSeek(ratio, identity(current))
            if (current.duration > 0L) elapsed.text = time((ratio.toDouble() * current.duration).toLong())
        }
    }

    private fun identity(player: Player) = player.currentMediaItem?.mediaId.orEmpty() to player.currentMediaItemIndex
    private fun commitSeek(ratio: Float, expected: Pair<String, Int>) {
        val current = player ?: return
        val duration = current.duration
        if (!ratio.isFinite() || identity(current) != expected || duration <= 0L ||
            duration == C.TIME_UNSET || !current.isCurrentMediaItemSeekable) return
        current.seekTo((ratio.coerceIn(0f, 1f).toDouble() * duration).toLong().coerceIn(0L, duration))
    }

    private fun renderPlayer() {
        if (_binding == null) return
        val current = player
        val item = current?.currentMediaItem
        renderVideo()
        if (draggingSeek && (current == null || identity(current) != seekIdentity)) seekIdentity = null
        StreamingTypography.setText(binding.title, item?.mediaMetadata?.title ?: getString(R.string.streaming_queue_empty))
        StreamingTypography.setText(binding.artist, item?.mediaMetadata?.artist?.toString().orEmpty())
        val artwork = item?.let(StreamingArtwork::media)?.forContext(requireContext())
        val key = artwork?.requestKey
        val useCover = PreferenceUtil.isAdaptiveColor
        if (artworkKey != key || adaptive != useCover) {
            artworkKey = key
            adaptive = useCover
            applyArtworkPalette(null)
            artworkRequests?.loadPlayerArtwork(artwork, binding.artwork, useCover, R.drawable.default_audio_art) { color ->
                if (_binding != null && artworkKey == key && adaptive == true) applyArtworkPalette(color)
            }
        }
        val onlineTrack = item?.toLibraryTrack(current?.duration ?: 0L)
        if (item != null && item.mediaId.startsWith("content://")) {
            val duration = current.duration.takeIf { it > 0L } ?: item.mediaMetadata.durationMs ?: 0L
            if (localMode) {
                if (lyricsModel.state.value.trackId != null) lyricsModel.clear()
            } else lyricsModel.loadLocal(item.mediaId, duration)
        } else lyricsModel.load(onlineTrack)
        val active = current?.playWhenReady == true && current.playbackState != Player.STATE_ENDED &&
            current.playerError == null
        binding.playPause.setIconResource(if (active) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        binding.playPause.contentDescription = getString(if (active) R.string.streaming_pause else R.string.streaming_play)
        binding.playPause.isEnabled = item != null
        binding.favorite.isEnabled = onlineTrack != null
        binding.addPlaylist.isEnabled = onlineTrack != null
        for (index in 0 until binding.toolbar.menu.size()) binding.toolbar.menu.getItem(index).isEnabled = item != null
        binding.download.isEnabled = onlineTrack != null
        binding.previous.isEnabled = current?.hasPreviousMediaItem() == true
        binding.next.isEnabled = current?.hasNextMediaItem() == true
        binding.queue.isEnabled = current != null && current.mediaItemCount > 0
        binding.queue.contentDescription = if (item != null)
            getString(R.string.streaming_queue_summary, current.currentMediaItemIndex + 1, current.mediaItemCount)
            else getString(R.string.streaming_queue)
        tooltip(binding.queue, binding.queue.contentDescription)
        val shuffle = session.shuffleMode.value
        // Mode controls stay compact; the fixed five-action transport keeps Play centered.
        styleToggle(binding.shuffle, shuffle != StreamingShuffleMode.OFF)
        binding.shuffle.text = ""
        binding.shuffle.setIconResource(if (shuffle == StreamingShuffleMode.SMART)
            R.drawable.ic_shuffle_on_circled else R.drawable.ic_shuffle)
        binding.shuffle.contentDescription = when (shuffle) {
            StreamingShuffleMode.OFF -> getString(R.string.retro_yt_shuffle_off)
            StreamingShuffleMode.RANDOM -> getString(R.string.retro_yt_shuffle_mode_label,
                getString(R.string.retro_yt_shuffle_random))
            StreamingShuffleMode.SMART -> getString(R.string.retro_yt_shuffle_smart)
        }
        tooltip(binding.shuffle, binding.shuffle.contentDescription)
        ViewCompat.setStateDescription(binding.shuffle, binding.shuffle.contentDescription)
        val repeat = current?.repeatMode ?: Player.REPEAT_MODE_OFF
        binding.repeat.setIconResource(if (repeat == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        binding.repeat.contentDescription = getString(when (repeat) {
            Player.REPEAT_MODE_ALL -> R.string.streaming_repeat_all
            Player.REPEAT_MODE_ONE -> R.string.streaming_repeat_one
            else -> R.string.streaming_repeat_off
        })
        styleToggle(binding.repeat, repeat != Player.REPEAT_MODE_OFF)
        binding.repeat.text = ""
        tooltip(binding.repeat, binding.repeat.contentDescription)
        ViewCompat.setStateDescription(binding.repeat, binding.repeat.contentDescription)
        binding.modeSummary.isVisible = shuffle != StreamingShuffleMode.OFF || repeat != Player.REPEAT_MODE_OFF
        binding.shuffle.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        binding.repeat.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        binding.modeSummary.text = listOfNotNull(
            binding.shuffle.contentDescription.takeIf { shuffle != StreamingShuffleMode.OFF },
            binding.repeat.contentDescription.takeIf { repeat != Player.REPEAT_MODE_OFF }
        ).joinToString("  ·  ")
        binding.shuffle.isEnabled = item != null
        binding.repeat.isEnabled = item != null
        binding.timer.isEnabled = item != null
        listOf(binding.playPause, binding.previous, binding.next, binding.shuffle, binding.repeat,
            binding.favorite, binding.addPlaylist, binding.queue, binding.timer).forEach {
            it.alpha = if (it.isEnabled) 1f else 0.38f
        }
        val disconnected = session.connectionError.value
        val failed = current?.playerError != null || disconnected
        val buffering = current?.playbackState == Player.STATE_BUFFERING
        val extras = current?.sessionExtras ?: Bundle.EMPTY
        val feedFailed = extras.getBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_FAILED)
        val feedLoading = extras.getBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_LOADING)
        val feedChanged = extras.getBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_CHANGED)
        val videoFailed = selectedPage == 2 && extras.getBoolean(StreamingSessionCommands.KEY_VIDEO_FAILED)
        // Keep actionable failures beside the existing explanation and Retry button.
        // Fullscreen is entered only by an explicit action, so recovery cannot reopen it.
        if (fullscreenVideo && (failed || videoFailed || (feedFailed && !feedChanged))) {
            setFullscreenVideo(false)
        }
        if (localMode && current != null) movie?.render(current, active, failed || videoFailed)
        binding.playbackStatus.isVisible = failed || buffering || feedFailed || feedLoading || feedChanged || videoFailed
        binding.buffering.isVisible = !failed && (buffering || (feedLoading && !feedFailed && !feedChanged))
        binding.retry.isVisible = failed || (feedFailed && !feedChanged) || videoFailed
        binding.status.setText(when {
            disconnected -> R.string.streaming_connection_error
            failed -> R.string.streaming_playback_error
            buffering -> R.string.streaming_buffering
            videoFailed -> R.string.retro_yt_video_unavailable
            feedChanged -> R.string.retro_yt_player_queue_feed_changed
            feedFailed -> R.string.retro_yt_player_queue_feed_failed
            else -> R.string.retro_yt_player_queue_feed_loading
        })
        val quality = StreamingQuality.fromName(extras.getString(StreamingSessionCommands.KEY_QUALITY)) ?: StreamingQuality.MAXIMUM
        binding.quality.text = getString(when (quality) {
            StreamingQuality.AUTO -> R.string.retro_yt_player_quality_auto
            StreamingQuality.MAXIMUM -> R.string.retro_yt_player_quality_maximum
            StreamingQuality.HIGH -> R.string.retro_yt_player_quality_high
            StreamingQuality.DATA_SAVER -> R.string.retro_yt_player_quality_saver
        })
        binding.quality.contentDescription = getString(R.string.streaming_quality_selected, getString(qualityLabel(quality)))
        tooltip(binding.quality, binding.quality.contentDescription)
        val bitrate = extras.getInt(StreamingSessionCommands.KEY_BITRATE_KBPS)
        val codec = extras.getString(StreamingSessionCommands.KEY_CODEC)
            ?: extras.getString(StreamingSessionCommands.KEY_MIME_TYPE).orEmpty()
        binding.audioDetails.isVisible = bitrate > 0
        binding.audioDetails.text = if (bitrate > 0) getString(R.string.streaming_quality_details, bitrate, codec) else ""
        renderFavorite()
        renderTimer()
        updateProgress()
    }

    private fun renderFavorite() {
        if (_binding == null) return
        val id = player?.currentMediaItem?.toLibraryTrack(player?.duration ?: 0L)?.id
        val selected = id != null && library.state.value.isFavorite(id)
        val pending = id?.let { library.state.value.favoriteChange(it, account.selectedAccountKey) }
        binding.favoriteSync.isVisible = pending != null
        binding.favoriteSync.text = getString(when {
            pending?.failure != null -> R.string.streaming_favorite_sync_failed
            pending?.favorite == false -> R.string.retro_yt_unlike_waiting
            else -> R.string.retro_yt_like_waiting
        })
        binding.favoriteSync.contentDescription = getString(R.string.retro_yt_like_retry)
        binding.favorite.setIconResource(if (selected) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        binding.favorite.contentDescription = getString(if (selected) R.string.streaming_remove_favorite else R.string.streaming_add_favorite)
        styleToggle(binding.favorite, selected)
        tooltip(binding.favorite, binding.favorite.contentDescription)
        tooltip(binding.addPlaylist, getString(R.string.streaming_add_playlist))
    }

    private fun tooltip(view: View, text: CharSequence?) {
        val label = text?.toString().orEmpty()
        if (tooltips[view.id] == label) return
        tooltips[view.id] = label
        TooltipCompat.setTooltipText(view, label)
    }

    private fun styleToggle(button: MaterialButton, selected: Boolean) {
        button.isSelected = selected
        ViewCompat.setStateDescription(button, getString(if (selected) R.string.streaming_enabled else R.string.streaming_disabled))
        val tint = accent()
        val foreground = if (selected) contrastingForeground(tint) else MaterialColors.getColor(button,
            com.google.android.material.R.attr.colorOnSurface)
        button.backgroundTintList = ColorStateList.valueOf(if (selected) tint else Color.TRANSPARENT)
        button.iconTint = ColorStateList.valueOf(foreground)
        button.setTextColor(foreground)
        button.strokeColor = ColorStateList.valueOf(foreground)
        button.strokeWidth = if (selected) resources.displayMetrics.density.toInt().coerceAtLeast(1) else 0
    }

    private fun accent() = playerAccent ?: MaterialColors.getColor(binding.root,
        com.google.android.material.R.attr.colorPrimary)

    private fun applyArtworkPalette(cover: Int?) {
        val surface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurface)
        val contrastSurface = streamingContrastBackground(surface,
            MaterialColors.getColor(binding.root, android.R.attr.colorBackground))
        val foreground = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface)
        val colors = StreamingPlayerColors.resolve(contrastSurface, foreground,
            MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorPrimary), cover)
        val tint = colors.accent
        val bottom = colors.bottom
        if (!PreferenceUtil.isLiquidGlass) {
            playerBackground = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(colors.top, bottom))
            binding.root.background = playerBackground
        }
        navigationSurface = bottom
        playerAccent = tint
        binding.playPause.backgroundTintList = ColorStateList.valueOf(tint)
        binding.playPause.iconTint = ColorStateList.valueOf(colors.onAccent)
        binding.seek.trackInactiveTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(foreground, 52))
        binding.seek.thumbTintList = ColorStateList.valueOf(tint)
        binding.seek.trackActiveTintList = ColorStateList.valueOf(tint)
        binding.localVideo.apply {
            videoPlay.backgroundTintList = binding.playPause.backgroundTintList
            videoPlay.iconTint = binding.playPause.iconTint
            videoSeek.thumbTintList = binding.seek.thumbTintList
            videoSeek.trackActiveTintList = binding.seek.trackActiveTintList
            videoSeek.trackInactiveTintList = binding.seek.trackInactiveTintList
        }
        stylePageTabs()
        binding.buffering.setIndicatorColor(tint)
        binding.quality.setTextColor(tint)
        binding.download.backgroundTintList = ColorStateList.valueOf(ColorUtils.blendARGB(bottom, tint, 0.16f))
        binding.download.iconTint = ColorStateList.valueOf(foreground)
        binding.download.setTextColor(foreground)
        binding.downloads.iconTint = ColorStateList.valueOf(foreground)
        binding.downloads.setTextColor(foreground)
        binding.downloads.strokeColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(foreground, 72))
        binding.lyrics.setAccentColor(tint)
        updateNavigationSurface()
        styleToggle(binding.shuffle, session.shuffleMode.value != StreamingShuffleMode.OFF)
        styleToggle(binding.repeat, (player?.repeatMode ?: Player.REPEAT_MODE_OFF) != Player.REPEAT_MODE_OFF)
        renderFavorite()
        renderTimer()
    }

    private fun contrastingForeground(background: Int): Int =
        if (ColorUtils.calculateContrast(Color.WHITE, background) >=
            ColorUtils.calculateContrast(Color.BLACK, background)) Color.WHITE else Color.BLACK

    @Suppress("DEPRECATION")
    private fun updateNavigationSurface() {
        val window = dialog?.window ?: return
        val surface = navigationSurface ?: MaterialColors.getColor(binding.root,
            com.google.android.material.R.attr.colorSurface)
        // On older releases the navigation bar is outside the content bounds. Give
        // it the same finish; newer edge-to-edge releases draw the footer beneath it.
        window.navigationBarColor = surface
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, binding.root).isAppearanceLightNavigationBars =
            ColorUtils.calculateLuminance(surface) > 0.5
    }

    private fun time(ms: Long) = if (localMode) android.text.format.DateUtils.formatElapsedTime(ms / 1000L)
        else formatStreamingTime(requireContext(), ms)

    private fun updateProgress() {
        if (_binding == null || (draggingSeek && seekIdentity != null)) return
        val current = player
        val duration = current?.duration?.takeIf { it > 0 } ?: current?.currentMediaItem?.mediaMetadata?.durationMs ?: C.TIME_UNSET
        val known = duration > 0L && duration != C.TIME_UNSET
        val position = current?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val seek = if (localMode) binding.localVideo.videoSeek else binding.seek
        val elapsed = if (localMode) binding.localVideo.videoElapsed else binding.elapsed
        val total = if (localMode) binding.localVideo.videoDuration else binding.duration
        seek.isEnabled = known && current?.isCurrentMediaItemSeekable == true && current.playerError == null
        if (localMode) {
            binding.localVideo.backTen.isEnabled = seek.isEnabled
            binding.localVideo.aheadTen.isEnabled = seek.isEnabled
        }
        seek.value = if (known) (position.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f
        if (displayedSecond != position / 1000 || displayedDuration != duration) {
            elapsed.text = time(position)
            if (displayedDuration != duration) total.text = if (known)
                time(duration) else getString(R.string.streaming_duration_unknown)
            seek.contentDescription = getString(R.string.streaming_time_description, elapsed.text, total.text)
            displayedSecond = position / 1000
            displayedDuration = duration
        }
        if (selectedPage == 1) binding.lyrics.updatePosition(position)
    }

    private fun shouldUpdateProgress(): Boolean {
        val current = player ?: return false
        return current.currentMediaItem != null && current.isPlaying
    }

    private fun renderTimer() {
        if (_binding == null) return
        val remaining = (player?.sessionExtras?.getLong(StreamingSessionCommands.KEY_SLEEP_AT) ?: 0L) - System.currentTimeMillis()
        binding.timer.contentDescription = if (remaining > 0L) getString(R.string.streaming_timer_remaining,
            formatStreamingTime(requireContext(), remaining)) else getString(R.string.streaming_sleep_timer)
        styleToggle(binding.timer, remaining > 0L)
        tooltip(binding.timer, getString(R.string.streaming_sleep_timer))
    }

    private fun shareCurrentTrack() {
        val item = player?.currentMediaItem ?: return
        val online = StreamingUrls.isVideoId(item.mediaId)
        val content = "${item.mediaMetadata.title?.toString().orEmpty()}\n${if (online) StreamingUrls.watchUrl(item.mediaId) else item.mediaId}"
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = if (online) "text/plain" else "video/*"
                if (online) putExtra(Intent.EXTRA_TEXT, content) else {
                    putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse(item.mediaId))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }, getString(R.string.streaming_share)))
        } catch (_: ActivityNotFoundException) {
            showMessage(R.string.streaming_setting_failed)
        }
    }

    private fun showQuality() {
        var chosen = StreamingQuality.fromName(player?.sessionExtras?.getString(StreamingSessionCommands.KEY_QUALITY)) ?: StreamingQuality.MAXIMUM
        val qualities = StreamingQuality.entries
        val labels = qualities.map { quality -> getString(qualityLabel(quality)) + "\n" + getString(when (quality) {
            StreamingQuality.AUTO -> R.string.streaming_quality_auto_detail
            StreamingQuality.MAXIMUM -> R.string.streaming_quality_maximum_detail
            StreamingQuality.HIGH -> R.string.streaming_quality_high_detail
            StreamingQuality.DATA_SAVER -> R.string.streaming_quality_saver_detail
        }) }.toTypedArray()
        optionsDialog?.dismiss()
        val choices = ArrayAdapter(requireContext(), R.layout.item_streaming_quality, android.R.id.text1, labels)
        optionsDialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.streaming_quality)
            .setSingleChoiceItems(choices, qualities.indexOf(chosen)) { _, which -> chosen = qualities[which] }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> sendCommand(StreamingSessionCommands.SET_QUALITY,
                Bundle().apply { putString(StreamingSessionCommands.KEY_QUALITY, chosen.name) }) }.show()
        val shown = optionsDialog
        shown?.listView?.post {
            // Keep the first option's complete label visible without changing the checked quality.
            if (optionsDialog === shown) shown.listView.setSelectionFromTop(0, 0)
        }
    }

    private fun showTimer() {
        val minutes = listOf(0, 15, 30, 45, 60, 90, 120)
        val labels = minutes.map { if (it == 0) getString(R.string.streaming_timer_off)
            else getString(R.string.streaming_timer_minutes, it) }.toTypedArray()
        optionsDialog?.dismiss()
        optionsDialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.streaming_sleep_timer)
            .setItems(labels) { _, which -> sendCommand(StreamingSessionCommands.SET_SLEEP_TIMER,
                Bundle().apply { putInt(StreamingSessionCommands.KEY_SLEEP_MINUTES, minutes[which]) }) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun sendCommand(command: SessionCommand, extras: Bundle) {
        val context = context ?: return
        session.withController { current ->
            val future = current.sendCustomCommand(command, extras)
            future.addListener({
                if (_binding == null) return@addListener
                if (runCatching { future.get().resultCode }.getOrNull() != SessionResult.RESULT_SUCCESS)
                    showMessage(R.string.streaming_setting_failed)
                else renderPlayer()
            }, ContextCompat.getMainExecutor(context))
        }
    }

    private fun qualityLabel(quality: StreamingQuality) = when (quality) {
        StreamingQuality.AUTO -> R.string.streaming_quality_auto
        StreamingQuality.MAXIMUM -> R.string.streaming_quality_maximum
        StreamingQuality.HIGH -> R.string.streaming_quality_high
        StreamingQuality.DATA_SAVER -> R.string.streaming_quality_saver
    }
    private fun showMessage(resource: Int) { _binding?.let { Snackbar.make(it.root, resource, Snackbar.LENGTH_LONG).show() } }

    override fun onStop() {
        draggingSeek = false
        seekIdentity = null
        lyricsModel.clear()
        binding.localVideo.root.keepScreenOn = false
        binding.video.player = null
        // The service retains playback while the view sleeps; online video becomes audio-only.
        if (selectedPage == 2) session.setVideoEnabled(false)
        super.onStop()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("playerPage", selectedPage)
        outState.putBoolean("fullscreenVideo", fullscreenVideo)
        outState.putBoolean("localMovie", localMode)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroyView() {
        displayedSecond = Long.MIN_VALUE
        displayedDuration = Long.MIN_VALUE
        optionsDialog?.dismiss()
        optionsDialog = null
        artworkRequests?.clear(binding.artwork)
        binding.video.player = null
        if (localMode && fullscreenVideo) {
            setImmersive(false)
            movie?.setFullscreen(false)
        }
        restoreMovieFullscreen = false
        movie = null
        localMode = false
        lastLocalId = null
        artworkRequests = null
        _binding = null
        artworkKey = null
        adaptive = null
        playerAccent = null
        playerBackground = null
        navigationSurface = null
        tooltips.clear()
        fullscreenVideo = false
        fullscreenBack.isEnabled = false
        fullscreenBack.remove()
        super.onDestroyView()
    }
    companion object {
        const val TAG = "streaming_full_player"
        fun show(fragmentManager: FragmentManager, openVideo: Boolean = false) {
            if (fragmentManager.isStateSaved) return
            val existing = fragmentManager.findFragmentByTag(TAG) as? StreamingPlayerSheet
            if (existing != null) {
                if (openVideo) {
                    existing.openVideoOnReady = existing._binding == null
                    existing.selectedPage = 2
                    existing._binding?.pages?.getTabAt(2)?.select()
                }
            } else {
                StreamingPlayerSheet().apply {
                    arguments = Bundle().apply { putBoolean("openVideo", openVideo) }
                }.show(fragmentManager, TAG)
            }
        }
    }
}
