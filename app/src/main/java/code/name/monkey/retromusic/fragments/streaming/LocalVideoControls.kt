package code.name.monkey.retromusic.fragments.streaming

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.widget.TooltipCompat
import androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.view.setMargins
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.SheetStreamingPlayerBinding
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.color.MaterialColors

/** The movie and music layouts share one Media3 surface, session and progress clock. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LocalVideoControls(
    private val sheet: SheetStreamingPlayerBinding,
    private val player: () -> Player?,
    private val requestFullscreen: (Boolean) -> Unit,
    dismiss: () -> Unit,
    share: () -> Unit
) {
    private val b = sheet.localVideo
    private val sheetParams = b.root.layoutParams
    private val context = b.root.context
    private val config = context.resources.configuration
    private val density = context.resources.displayMetrics.density
    private val split = config.screenWidthDp >= 580 && config.screenWidthDp > config.screenHeightDp
    private var full = false
    private var zoom = false
    private var ratio = "16:9"
    private var inset = 0
    private var retry = false

    init {
        b.videoToolbar.setNavigationOnClickListener { dismiss() }
        b.videoToolbar.menu.add(R.string.retro_yt_player_lyrics).setOnMenuItemClickListener {
            sheet.pages.getTabAt(1)?.select()
            true
        }
        b.videoToolbar.menu.add(R.string.streaming_share).setOnMenuItemClickListener {
            share()
            true
        }
        b.videoPlay.setOnClickListener {
            if (retry) sheet.retry.performClick() else sheet.playPause.performClick()
        }
        b.backTen.setOnClickListener { skip(-10_000L) }
        b.aheadTen.setOnClickListener { skip(10_000L) }
        b.fit.setOnClickListener {
            zoom = !zoom
            layout()
        }
        b.tapVideo.setOnClickListener {
            if (full) b.panel.isVisible = !b.panel.isVisible else requestFullscreen(true)
        }
        b.expand.setOnClickListener { requestFullscreen(!full) }
        listOf(b.backTen, b.aheadTen).forEach { TooltipCompat.setTooltipText(it, it.contentDescription) }
    }

    fun attach(visible: Boolean) {
        b.root.isVisible = visible
        b.root.keepScreenOn = false
        zoom = false
        ratio = "16:9"
        sheet.video.useController = !visible
        (sheet.video.parent as? ViewGroup)?.removeView(sheet.video)
        val target = if (visible) b.viewport else sheet.artworkPanel
        target.addView(sheet.video, 0, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (visible) {
            LiquidGlass.installPane(b.panel, 28f)
            setFullscreen(false)
        } else sheet.video.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    fun setBottomInset(bottom: Int) {
        inset = bottom
        b.root.updatePadding(bottom = if (full) 0 else bottom)
        b.panel.updateLayoutParams<LayoutParams> { bottomMargin = (12 * density).toInt() + if (full) bottom else 0 }
    }

    fun setFullscreen(enabled: Boolean, windowContent: FrameLayout? = null) {
        // Material keeps status and gesture padding on the bottom sheet even after
        // system bars are hidden. Use the dialog's edge-to-edge host while immersive.
        if (enabled && windowContent != null && b.root.parent === sheet.root) {
            sheet.root.removeView(b.root)
            windowContent.addView(b.root, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else if (!enabled && b.root.parent !== sheet.root) {
            (b.root.parent as? ViewGroup)?.removeView(b.root)
            sheet.root.addView(b.root, sheetParams)
        }
        full = enabled
        b.root.setBackgroundColor(if (full) Color.BLACK else Color.TRANSPARENT)
        b.videoToolbar.isVisible = !full
        b.panel.isVisible = true
        b.videoTitle.isVisible = !full
        b.videoDetails.isVisible = !full && b.videoDetails.text.isNotEmpty()
        // In immersive mode the controls can sit over any frame, including white subtitles.
        b.surface.background = if (full) GradientDrawable().apply {
            cornerRadius = 28 * density
            val surface = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorSurface)
            setColor(ColorUtils.setAlphaComponent(surface, 232))
        } else null
        b.expand.setIconResource(if (full) R.drawable.movie_exit else R.drawable.ic_fullscreen)
        b.expand.contentDescription = context.getString(if (full) R.string.retro_yt_player_exit_fullscreen
            else R.string.retro_yt_player_fullscreen)
        TooltipCompat.setTooltipText(b.expand, b.expand.contentDescription)
        b.tapVideo.contentDescription = context.getString(if (full) R.string.movie_show_controls
            else R.string.retro_yt_player_fullscreen)
        setBottomInset(inset)
        layout()
    }

    private fun layout() {
        val side = split && !full
        b.panel.updateLayoutParams<LayoutParams> {
            width = if (side) ((config.screenWidthDp * .42f).coerceIn(272f, 450f) * density).toInt() else 0
            startToStart = if (side) LayoutParams.UNSET else LayoutParams.PARENT_ID
            topToBottom = if (side) R.id.videoToolbar else LayoutParams.UNSET
        }
        b.viewport.clipToOutline = !full
        b.viewport.updateLayoutParams<LayoutParams> {
            dimensionRatio = if (full || zoom) null else ratio
            setMargins(if (full) 0 else (14 * density).toInt())
            endToStart = if (side) R.id.panel else LayoutParams.UNSET
            endToEnd = if (side) LayoutParams.UNSET else LayoutParams.PARENT_ID
            topToTop = if (full) LayoutParams.PARENT_ID else LayoutParams.UNSET
            topToBottom = if (full) LayoutParams.UNSET else R.id.videoToolbar
            bottomToTop = if (full || side) LayoutParams.UNSET else R.id.panel
            bottomToBottom = if (full || side) LayoutParams.PARENT_ID else LayoutParams.UNSET
        }
        sheet.video.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        b.fit.setIconResource(if (zoom) R.drawable.movie_fit else R.drawable.movie_zoom)
        b.fit.contentDescription = context.getString(if (zoom) R.string.movie_fit else R.string.movie_zoom)
        TooltipCompat.setTooltipText(b.fit, b.fit.contentDescription)
        b.videoTitle.maxLines = if (side || config.screenHeightDp < 500) 1 else 2
    }

    fun render(current: Player, active: Boolean, failed: Boolean) {
        retry = failed
        val meta = current.currentMediaItem?.mediaMetadata
        b.root.keepScreenOn = current.isPlaying
        b.videoTitle.text = meta?.title ?: context.getString(R.string.local_movie)
        val size = current.videoSize
        val resolution = if (size.width > 0 && size.height > 0) {
            val aspect = "${size.width}:${size.height}"
            if (ratio != aspect) {
                ratio = aspect
                layout()
            }
            context.getString(R.string.movie_resolution, size.width, size.height)
        } else null
        b.videoDetails.text = when {
            failed -> context.getString(R.string.local_movie_error)
            current.playbackState == Player.STATE_BUFFERING -> context.getString(R.string.streaming_buffering)
            else -> listOfNotNull(meta?.artist?.takeIf { it.isNotBlank() }, resolution).joinToString("  ·  ")
        }
        b.videoDetails.isVisible = !full && b.videoDetails.text.isNotEmpty()
        b.videoPlay.setIconResource(when {
            failed -> R.drawable.ic_refresh
            active -> R.drawable.ic_pause
            else -> R.drawable.ic_play_arrow
        })
        b.videoPlay.contentDescription = context.getString(when {
            failed -> R.string.streaming_retry
            active -> R.string.streaming_pause
            else -> R.string.streaming_play
        })
    }

    private fun skip(delta: Long) {
        val current = player() ?: return
        if (!current.isCurrentMediaItemSeekable || current.duration <= 0 || current.playerError != null) return
        current.seekTo((current.currentPosition + delta).coerceIn(0L, current.duration))
    }
}
