package code.name.monkey.retromusic.streaming

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.MainActivity
import code.name.monkey.retromusic.fragments.streaming.StreamingPlayerSheet
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.StreamingTypography
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.bumptech.glide.Glide
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import android.content.res.ColorStateList
import code.name.monkey.retromusic.glide.streaming.StreamingPlayerColors
import code.name.monkey.retromusic.glide.streaming.loadPlayerArtwork
import code.name.monkey.retromusic.glide.streaming.streamingContrastBackground
import com.google.android.material.color.MaterialColors
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import code.name.monkey.retromusic.streaming.jam.JamRole
import code.name.monkey.retromusic.streaming.jam.JamSheet

/** Activity-owned compact player; it survives navigation and stops UI polling in the background. */
class StreamingMiniPlayer(
    private val activity: MainActivity,
    private val session: StreamingSessionViewModel,
    private val settings: StreamingSettings,
    library: StreamingLibraryRepository
) {
    private val root = activity.findViewById<View>(R.id.streamingMiniPlayer)
    private val artwork = root.findViewById<ShapeableImageView>(R.id.streamingMiniArtwork)
    private val artworkRequests = Glide.with(activity)
    private val title = root.findViewById<TextView>(R.id.streamingMiniTitle)
    private val artist = root.findViewById<TextView>(R.id.streamingMiniArtist)
    private val play = root.findViewById<MaterialButton>(R.id.streamingMiniPlay)
    private val next = root.findViewById<MaterialButton>(R.id.streamingMiniNext)
    private val progress = root.findViewById<LinearProgressIndicator>(R.id.streamingMiniProgress)
    private val originalButton = play.backgroundTintList
    private val originalIcon = play.iconTint
    private val originalProgress = progress.indicatorColor.first()
    private var artworkKey: String? = null
    private var adaptive = PreferenceUtil.isAdaptiveColor
    private var openAction = 0
    private var streamingDestination = false
    private var streamingPlayerAvailable = false
    private var windowInsets: WindowInsetsCompat? = null
    private val surfaceVisible = MutableStateFlow(false)
    private val density = activity.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    init {
        StreamingTypography.configureCompact(title, artist)
        TooltipCompat.setTooltipText(play, play.contentDescription)
        TooltipCompat.setTooltipText(next, next.contentDescription)
        if (PreferenceUtil.isLiquidGlass) {
            // Inside the rounded island the progress is a floating rounded track, not a cut bar.
            progress.trackCornerRadius = dp(2)
            progress.trackThickness = dp(3)
            progress.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                height = dp(3)
                marginStart = dp(20)
                marginEnd = dp(20)
                bottomMargin = dp(6)
            }
        }
        root.setOnClickListener {
            if (session.jam.state.value.role == JamRole.GUEST) JamSheet.show(activity.supportFragmentManager)
            else StreamingPlayerSheet.show(activity.supportFragmentManager)
        }
        play.setOnClickListener {
            if (session.jam.state.value.role == JamRole.GUEST) {
                session.jam.playPause()
                return@setOnClickListener
            }
            val current = session.controller.value
            if (current?.playWhenReady == true && current.playbackState != Player.STATE_ENDED &&
                current.playerError == null) current.pause() else session.resumePlayback()
        }
        next.setOnClickListener {
            if (session.jam.state.value.role == JamRole.GUEST) session.jam.next()
            else session.withController { it.seekToNextMediaItem() }
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGeometry() }
        activity.navigationView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGeometry() }
        // Reattach even when the last checkpoint could not be written.
        if (settings.streamingPreferred.value) session.connect()
        activity.lifecycleScope.launch {
            try {
                if (library.load().playback.tracks.isNotEmpty()) session.connect()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(session.controller, session.revision, settings.streamingPreferred, surfaceVisible,
                    session.jam.state) { _, _, _, _, _ -> Unit }
                    .collectLatest {
                        refresh()
                        while (root.isVisible && session.controller.value?.isPlaying == true) {
                            delay(1000)
                            updateProgress()
                        }
                    }
            }
        }
    }

    fun onInsetsChanged(insets: WindowInsetsCompat) {
        windowInsets = insets
        refresh()
    }

    fun onDestinationChanged(isStreaming: Boolean) {
        streamingDestination = isStreaming
        refresh()
        root.post { updateGeometry() }
    }

    fun onAdaptiveColorChanged() = refresh()

    private fun applyCoverColor(cover: Int?) {
        if (cover == null) {
            play.backgroundTintList = originalButton
            play.iconTint = originalIcon
            progress.setIndicatorColor(originalProgress)
            return
        }
        val surface = streamingContrastBackground(MaterialColors.getColor(root,
            com.google.android.material.R.attr.colorSurface), MaterialColors.getColor(root, android.R.attr.colorBackground))
        val colors = StreamingPlayerColors.resolve(surface, MaterialColors.getColor(root,
            com.google.android.material.R.attr.colorOnSurface), originalProgress, cover)
        play.backgroundTintList = ColorStateList.valueOf(colors.accent)
        play.iconTint = ColorStateList.valueOf(colors.onAccent)
        progress.setIndicatorColor(colors.accent)
    }

    private fun refresh() {
        if (activity.isDestroyed) return
        val controller = session.controller.value
        val item = controller?.currentMediaItem
        val jam = session.jam.state.value
        val guest = jam.role == JamRole.GUEST
        val available = guest || (item != null && (streamingDestination || settings.streamingPreferred.value))
        streamingPlayerAvailable = available
        val visible = available && windowInsets?.isVisible(WindowInsetsCompat.Type.ime()) != true
        if (root.isVisible != visible) root.isVisible = visible
        surfaceVisible.value = visible
        // Playback owns the album ambience, independently of the mini player's visibility.
        // Opening the keyboard or dismissing the full player must not erase that background.
        val cover = when {
            guest -> jam.tracks.getOrNull(jam.index)?.let(StreamingArtwork::track)?.forContext(activity)
            available && item != null -> StreamingArtwork.media(item).forContext(activity)
            else -> null
        }
        val useCover = PreferenceUtil.isAdaptiveColor
        if (artworkKey != cover?.requestKey || adaptive != useCover) {
            adaptive = useCover
            applyCoverColor(null)
            val hadArtwork = artworkKey != null
            artworkKey = cover?.requestKey
            artworkRequests.clear(artwork)
            if (cover != null) {
                artworkRequests.loadPlayerArtwork(cover, artwork, adaptive, R.drawable.ic_album) { color ->
                    if (adaptive && artworkKey == cover.requestKey) applyCoverColor(color)
                }
            } else {
                if (hadArtwork) {
                    LiquidGlass.clearArtwork(root)
                }
                artwork.setImageResource(if (guest) R.drawable.ic_queue_music else R.drawable.ic_album)
            }
        }
        if (visible && guest) {
            val track = jam.tracks.getOrNull(jam.index)
            StreamingTypography.setText(title, track?.title ?: activity.getString(R.string.jam_title), animate = false)
            StreamingTypography.setText(artist, activity.getString(R.string.jam_guest_status), animate = false)
            updatePlayAction(jam.playing, failed = false)
            play.isEnabled = jam.allowControls && jam.tracks.isNotEmpty()
            next.isEnabled = jam.allowControls && jam.index < jam.tracks.lastIndex
            progress.progress = 0
        } else if (visible && item != null) {
            play.isEnabled = true
            StreamingTypography.setText(title, item.mediaMetadata.title?.toString().orEmpty(), animate = false)
            val artistText = when {
                controller.playerError != null -> activity.getString(R.string.streaming_mini_playback_failed)
                controller.playWhenReady && controller.playbackState == Player.STATE_BUFFERING ->
                    activity.getString(R.string.streaming_loading_audio)
                else -> item.mediaMetadata.artist?.toString().orEmpty()
            }
            StreamingTypography.setText(artist, artistText, animate = false)
            val playing = controller.playWhenReady && controller.playbackState != Player.STATE_ENDED &&
                controller.playerError == null
            updatePlayAction(playing, failed = controller.playerError != null)
            next.isEnabled = controller.hasNextMediaItem()
            updateProgress()
        }
        if (visible) {
            play.alpha = if (play.isEnabled) 1f else 0.38f
            next.alpha = if (next.isEnabled) 1f else 0.38f
            updateCardDescription(guest)
        }
        updateGeometry()
    }

    private fun updatePlayAction(playing: Boolean, failed: Boolean) {
        val label = activity.getString(when {
            failed -> R.string.streaming_playback_retry
            playing -> R.string.streaming_pause
            else -> R.string.streaming_play
        })
        if (play.contentDescription == label) return
        play.setIconResource(when {
            failed -> R.drawable.ic_refresh
            playing -> R.drawable.ic_pause
            else -> R.drawable.ic_play_arrow
        })
        play.contentDescription = label
        TooltipCompat.setTooltipText(play, label)
    }

    private fun updateCardDescription(guest: Boolean) {
        val action = if (guest) R.string.streaming_open_jam else R.string.streaming_open_player
        if (openAction != action) {
            openAction = action
            ViewCompat.replaceAccessibilityAction(root, AccessibilityActionCompat.ACTION_CLICK,
                activity.getString(action)) { view, _ -> view.performClick() }
        }
        val description = when {
            title.text.isBlank() && artist.text.isBlank() -> activity.getString(action)
            title.text.isBlank() -> artist.text
            artist.text.isBlank() -> title.text
            else -> activity.getString(R.string.streaming_mini_description, title.text, artist.text)
        }
        if (root.contentDescription != description) root.contentDescription = description
    }

    private fun updateProgress() {
        if (session.jam.state.value.role == JamRole.GUEST) { progress.progress = 0; return }
        val player = session.controller.value ?: return
        val nextProgress = if (player.duration > 0) {
            (player.currentPosition.coerceIn(0L, player.duration).toDouble() / player.duration * 1000).toInt()
        } else 0
        if (progress.progress != nextProgress) progress.progress = nextProgress
    }

    private fun updateGeometry() {
        val insets = (windowInsets ?: ViewCompat.getRootWindowInsets(root))?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val navigation = activity.navigationView
        val bottom = if (navigation.isVisible && navigation is BottomNavigationView)
            navigation.height.coerceAtLeast(activity.resources.getDimensionPixelSize(R.dimen.bottom_nav_height) +
                (insets?.bottom ?: 0)) else insets?.bottom ?: 0
        val rail = if (navigation.isVisible && navigation !is BottomNavigationView) navigation.width else 0
        val params = root.layoutParams as ViewGroup.MarginLayoutParams
        val left = dp(12) + (insets?.left ?: 0) + if (root.layoutDirection == View.LAYOUT_DIRECTION_LTR) rail else 0
        val right = dp(12) + (insets?.right ?: 0) + if (root.layoutDirection == View.LAYOUT_DIRECTION_RTL) rail else 0
        if (params.bottomMargin != bottom + dp(8) || params.leftMargin != left || params.rightMargin != right) {
            params.bottomMargin = bottom + dp(8)
            params.leftMargin = left
            params.rightMargin = right
            root.layoutParams = params
        }
        // Local lists already consume LibraryViewModel's player inset. Streaming has its own root.
        val content = activity.findViewById<View>(R.id.fragment_container)
        val contentParams = content.layoutParams as ViewGroup.MarginLayoutParams
        val keyboardVisible = windowInsets?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val playerHeight = if (root.isVisible) root.height.coerceAtLeast(dp(72)) + dp(8) else 0
        // Keep ownership while the IME hides the player, but reserve only its visible height.
        activity.setStreamingPlayerVisible(streamingPlayerAvailable, playerHeight)
        val reserved = if (!PreferenceUtil.isLiquidGlass && streamingDestination && !keyboardVisible) {
            bottom + playerHeight
        } else 0
        if (contentParams.bottomMargin != reserved) {
            contentParams.bottomMargin = reserved
            content.layoutParams = contentParams
        }
        activity.refreshGlassContentInsets()
    }
}
