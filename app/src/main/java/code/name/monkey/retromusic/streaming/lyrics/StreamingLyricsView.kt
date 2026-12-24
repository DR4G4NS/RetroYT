package code.name.monkey.retromusic.streaming.lyrics

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.view.isVisible
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.RetroYtLyricsViewBinding
import code.name.monkey.retromusic.lyrics.Lrc
import com.google.android.material.color.MaterialColors

/** Rendering only. Loading and cancellation belong to the sheet's lifecycle-aware ViewModel. */
class StreamingLyricsView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    private val binding = RetroYtLyricsViewBinding.inflate(LayoutInflater.from(context), this, true)
    private var rendered: StreamingLyricsState? = null
    private var positionMs = 0L
    private var activeLine = -1
    private var seek: ((Long) -> Unit)? = null
    private var retry: (() -> Unit)? = null

    init {
        binding.lyricsSynced.apply {
            setCurrentColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            setNormalColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> if (rendered?.phase == StreamingLyricsPhase.SYNCED &&
                        !rendered?.lyrics?.lines.isNullOrEmpty()) {
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
        binding.lyricsRetry.setOnClickListener { retry?.invoke() }
    }

    fun setAccentColor(color: Int) {
        binding.lyricsSynced.apply {
            setCurrentColor(color)
            setTimeTextColor(color)
            setTimelineTextColor(color)
            setTimelineColor(color)
        }
        binding.lyricsLoading.setIndicatorColor(color)
        binding.lyricsRetry.setTextColor(color)
    }

    fun bind(state: StreamingLyricsState, onSeek: (Long) -> Unit, onRetry: () -> Unit) {
        seek = onSeek
        retry = onRetry
        binding.lyricsSynced.setDraggable(state.phase == StreamingLyricsPhase.SYNCED) { time ->
            val callback = seek ?: return@setDraggable false
            callback(time)
            true
        }
        if (rendered == state) return
        if (rendered?.trackId != state.trackId) positionMs = 0L
        rendered = state
        activeLine = -1
        binding.lyricsSynced.contentDescription = null
        val synced = state.phase == StreamingLyricsPhase.SYNCED
        val plain = state.phase == StreamingLyricsPhase.PLAIN
        binding.lyricsSynced.isVisible = synced
        binding.lyricsPlainScroll.isVisible = plain
        binding.lyricsStatus.isVisible = !synced && !plain
        binding.lyricsLoading.isVisible = state.phase == StreamingLyricsPhase.LOADING
        binding.lyricsRetry.isVisible = state.phase == StreamingLyricsPhase.ERROR || state.phase == StreamingLyricsPhase.UNAVAILABLE
        binding.lyricsSource.isVisible = synced || plain
        binding.lyricsSource.setText(if (synced) R.string.retro_yt_lyrics_synced_source else R.string.retro_yt_lyrics_plain_source)
        binding.lyricsStatusText.setText(when (state.phase) {
            StreamingLyricsPhase.IDLE -> R.string.retro_yt_lyrics_idle
            StreamingLyricsPhase.LOADING -> R.string.retro_yt_lyrics_loading
            StreamingLyricsPhase.INSTRUMENTAL -> R.string.retro_yt_lyrics_instrumental
            StreamingLyricsPhase.ERROR -> if (state.failure == StreamingLyricsFailure.NETWORK) R.string.retro_yt_lyrics_network else R.string.retro_yt_lyrics_service
            else -> R.string.retro_yt_lyrics_unavailable
        })
        binding.lyricsPlain.text = if (plain) state.lyrics?.plainText.orEmpty() else ""
        val lines = if (synced) state.lyrics?.lines.orEmpty() else emptyList()
        binding.lyricsSynced.loadPreparsedLrc(lines.map { line -> Lrc().apply { time = line.timeMs; text = line.text } })
        if (plain) binding.lyricsPlainScroll.scrollTo(0, 0)
        updatePosition(positionMs)
    }

    fun updatePosition(position: Long) {
        positionMs = position.coerceAtLeast(0)
        val state = rendered ?: return
        if (state.phase != StreamingLyricsPhase.SYNCED) return
        binding.lyricsSynced.updateTime(positionMs)
        val lines = state.lyrics?.lines.orEmpty()
        val current = activeLyricLine(lines, positionMs)
        if (current != activeLine) {
            activeLine = current
            binding.lyricsSynced.contentDescription = lines.getOrNull(current)?.text?.let {
                context.getString(R.string.retro_yt_lyrics_accessibility, it)
            }
        }
    }

    override fun onDetachedFromWindow() {
        seek = null
        retry = null
        binding.lyricsSynced.setDraggable(false, null)
        super.onDetachedFromWindow()
    }
}
