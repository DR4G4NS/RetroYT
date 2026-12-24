package code.name.monkey.retromusic.wrapped

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogWrappedBinding
import code.name.monkey.retromusic.databinding.IncludeWrappedBinding
import code.name.monkey.retromusic.databinding.RowWrappedBinding
import code.name.monkey.retromusic.glide.RetroGlideExtension
import code.name.monkey.retromusic.glide.RetroGlideExtension.songCoverOptions
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import code.name.monkey.retromusic.glide.streaming.loadStreamingArtwork
import com.bumptech.glide.Glide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import java.text.NumberFormat
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val STORY = "wrapped"
private const val LOCAL = "local"
private val PlayerHistory.label get() =
    if (this == PlayerHistory.LOCAL) R.string.wrapped_local else R.string.wrapped_yt
private val PlayerHistory.sleeve get() = if (this == PlayerHistory.LOCAL) Sleeve.BLUE else Sleeve.PLUM

internal fun Fragment.bindWrapped(banner: IncludeWrappedBinding, player: PlayerHistory) {
    banner.root.setOnClickListener {
        if (isWrappedSeason() && parentFragmentManager.findFragmentByTag(STORY) == null) {
            WrappedDialog().apply { arguments = bundleOf(LOCAL to (player == PlayerHistory.LOCAL)) }
                .show(parentFragmentManager, STORY)
        }
    }
    banner.sleeve.sleeve = player.sleeve
    banner.sleeve.centerOn(banner.wrappedPlay)
    banner.open.setTextColor(player.sleeve.accent)
    viewLifecycleOwner.lifecycleScope.launch {
        viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val today = LocalDate.now()
            banner.root.isVisible = isWrappedSeason(today)
            banner.season.text = getString(R.string.wrapped_in_year, getString(player.label), today.year)
        }
    }
}

class WrappedDialog : DialogFragment(R.layout.dialog_wrapped) {
    private val model: WrappedViewModel by viewModel()
    private val player get() = if (requireArguments().getBoolean(LOCAL)) PlayerHistory.LOCAL else PlayerHistory.RETRO_YT
    private var binding: DialogWrappedBinding? = null
    private var clock: ValueAnimator? = null
    private var posterJob: Job? = null
    private var poster: Bitmap? = null
    private var pages = emptyList<Chapter>()
    private val number = NumberFormat.getIntegerInstance()
    private var holding = false
    private val story get() = (model.state.value as? StoryState.Ready)?.wrapped
    private val reducedMotion: Boolean get() {
        val context = requireContext()
        val enabled = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
            else Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        return !enabled || context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.WrappedStory)
        savedInstanceState?.let {
            model.index = it.getInt("chapter")
            model.fraction = it.getFloat("fraction")
            model.paused = it.getBoolean("paused")
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = DialogWrappedBinding.bind(view)
        binding = b
        ViewCompat.setOnApplyWindowInsetsListener(b.safeArea) { v, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = edges.left, top = edges.top, right = edges.right, bottom = edges.bottom)
            insets
        }
        b.art.sleeve = player.sleeve
        ViewCompat.setAccessibilityHeading(b.wrappedTitle, true)
        b.close.setOnClickListener { dismiss() }
        b.previous.setOnClickListener { go(model.index - 1) }
        b.next.setOnClickListener {
            if (model.state.value == StoryState.Failed) model.load(player) else go(model.index + 1)
        }
        b.pause.setOnClickListener {
            model.paused = !model.paused
            syncClock()
        }
        b.share.setOnClickListener { share(b) }
        gestures(b)
        viewLifecycleOwner.lifecycleScope.launch {
            model.state.collect {
                when (it) {
                    StoryState.Loading -> message(b, R.string.wrapped_loading)
                    StoryState.Empty -> message(b, R.string.wrapped_empty)
                    StoryState.Failed -> message(b, R.string.wrapped_failed)
                    is StoryState.Ready -> {
                        pages = it.wrapped.chapters()
                        model.index = model.index.coerceIn(pages.indices)
                        steps(b)
                        render(b, it.wrapped)
                    }
                }
            }
        }
        model.load(player)
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let {
            WindowCompat.setDecorFitsSystemWindows(it, false)
            WindowCompat.getInsetsController(it, it.decorView).isAppearanceLightNavigationBars = false
            it.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isWrappedSeason()) dismiss() else syncClock()
    }

    override fun onPause() {
        holding = false
        clock?.pause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("chapter", model.index)
        outState.putFloat("fraction", model.fraction)
        outState.putBoolean("paused", model.paused)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        stopClock()
        posterJob?.cancel()
        posterJob = null
        poster = null
        binding = null
        super.onDestroyView()
    }

    private fun message(b: DialogWrappedBinding, title: Int) = with(b) {
        wrappedBadge.setText(player.label)
        wrappedTitle.setText(title)
        listOf(steps, pause, previous, wrappedCaption, covers, wrappedMetric, rows, poster, note)
            .forEach { it.isVisible = false }
        wrappedDetail.isVisible = title == R.string.wrapped_empty
        wrappedDetail.setText(if (player == PlayerHistory.LOCAL) R.string.wrapped_empty_local else R.string.wrapped_empty_yt)
        navigation.isVisible = title == R.string.wrapped_failed
        next.setImageResource(R.drawable.ic_refresh)
        next.setContentDescription(getString(R.string.streaming_retry))
    }

    private fun steps(b: DialogWrappedBinding) {
        b.steps.isVisible = true
        b.steps.removeAllViews()
        for (page in pages) {
            val track = FrameLayout(requireContext()).apply { setBackgroundColor(0x44ffffff) }
            track.addView(View(requireContext()).apply { setBackgroundColor(Color.WHITE); pivotX = 0f })
            b.steps.addView(track, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(3) })
        }
    }

    private fun go(target: Int) {
        val data = story ?: return
        if (pages.isEmpty()) return
        model.index = if (target > pages.lastIndex) 0 else target.coerceAtLeast(0)
        model.fraction = 0f
        binding?.let { render(it, data) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun plays(count: Int) = resources.getQuantityString(R.plurals.wrapped_plays, count, number.format(count))

    private fun render(b: DialogWrappedBinding, data: Wrapped) = with(b) {
        stopClock()
        posterJob?.cancel()
        val page = pages[model.index]
        val end = page == Chapter.POSTER
        val skin = when (page) {
            Chapter.INTRO, Chapter.POSTER -> player.sleeve
            Chapter.TOTAL, Chapter.TRACKS -> Sleeve.PINE
            Chapter.ARTIST, Chapter.ARTISTS -> Sleeve.CHERRY
            Chapter.CALENDAR -> Sleeve.INDIGO
            Chapter.SONG -> if (player == PlayerHistory.LOCAL) Sleeve.PLUM else Sleeve.BLUE
        }
        art.sleeve = skin
        wrappedBadge.text = getString(R.string.wrapped_position, getString(player.label), model.index + 1, pages.size)
        steps.children.forEachIndexed { i, segment ->
            (segment as FrameLayout).getChildAt(0).scaleX = if (i < model.index || end) 1f else 0f
        }
        navigation.isVisible = true
        previous.isVisible = model.index > 0
        next.setImageResource(if (end) R.drawable.ic_refresh else R.drawable.ic_arrow_forward)
        next.contentDescription = getString(if (end) R.string.wrapped_again else R.string.wrapped_next)
        share.isVisible = end
        share.isEnabled = false
        poster.isVisible = end
        covers.isVisible = false
        rows.removeAllViews()
        note.text = null
        wrappedTitle.text = null
        wrappedCaption.text = null
        wrappedMetric.text = null
        wrappedMetric.setTextColor(skin.accent)
        wrappedDetail.text = null
        when (page) {
            Chapter.INTRO -> {
                artwork(b, data, data.topTracks.first(), stack = true)
                wrappedMetric.text = getString(R.string.wrapped_year, data.year)
                wrappedTitle.setText(R.string.wrapped_intro)
                wrappedDetail.setText(R.string.wrapped_intro_hint)
                if (data.partial) note.setText(R.string.wrapped_partial)
            }
            Chapter.TOTAL -> {
                wrappedMetric.text = number.format(data.plays)
                wrappedTitle.setText(R.string.wrapped_count)
                row(b, data, getString(R.string.wrapped_songs), data.tracks)
                if (data.artists > 0) row(b, data, getString(R.string.wrapped_artists), data.artists)
                row(b, data, getString(R.string.wrapped_days), data.days)
            }
            Chapter.ARTIST -> {
                val leader = data.topArtists.first()
                artwork(b, data, leader.lead)
                wrappedCaption.setText(R.string.wrapped_artist)
                wrappedTitle.text = leader.name
                wrappedDetail.text = plays(leader.plays)
            }
            Chapter.CALENDAR -> {
                val locale = resources.configuration.locales[0]
                wrappedCaption.setText(R.string.wrapped_pace)
                wrappedTitle.text = Month.of(data.peakMonth).getDisplayName(TextStyle.FULL_STANDALONE, locale)
                    .replaceFirstChar { it.titlecase(locale) }
                wrappedDetail.text = plays(data.months.max())
                chart(b, data)
                note.text = getString(R.string.wrapped_run,
                    resources.getQuantityString(R.plurals.wrapped_streak, data.streak, number.format(data.streak)))
            }
            Chapter.SONG -> {
                val first = data.topTracks.first()
                artwork(b, data, first)
                wrappedCaption.setText(R.string.wrapped_song)
                wrappedTitle.text = first.title
                wrappedDetail.text = listOf(first.artist, plays(first.plays)).filter(String::isNotBlank).joinToString("  ·  ")
            }
            Chapter.TRACKS, Chapter.ARTISTS -> {
                val tracks = page == Chapter.TRACKS
                wrappedTitle.setText(if (tracks) R.string.wrapped_hits else R.string.wrapped_people)
                if (tracks) data.topTracks.forEach { row(b, data, it.title, it.plays, it) }
                else data.topArtists.forEach { row(b, data, it.name, it.plays, it.lead) }
                if (tracks && data.topTracks.zipWithNext().any { it.first.plays == it.second.plays })
                    note.setText(R.string.wrapped_tied)
            }
            Chapter.POSTER -> {
                wrappedCaption.setText(R.string.wrapped_summary)
                poster.contentDescription = data.topTracks.joinToString(". ") { it.title }
                posterJob = viewLifecycleOwner.lifecycleScope.launch {
                    val bitmap = this@WrappedDialog.poster ?: WrappedPoster.render(requireContext().applicationContext,
                        data, skin, getString(player.label)).also { this@WrappedDialog.poster = it }
                    poster.setImageBitmap(bitmap)
                    share.isEnabled = true
                }
            }
        }
        rows.isVisible = rows.childCount > 0
        listOf(wrappedTitle, wrappedCaption, wrappedDetail, wrappedMetric, note).forEach { it.isVisible = it.text.isNotEmpty() }
        b.story.scrollTo(0, 0)
        val manual = reducedMotion
        pause.isVisible = !end && !manual
        frame(b, data, page, if (manual || end) 1f else model.fraction)
        if (!manual && !end) startClock(b, data, page)
    }

    private fun artwork(b: DialogWrappedBinding, data: Wrapped, track: RankedTrack, stack: Boolean = false) {
        b.covers.isVisible = true
        image(b.cover, data, track)
        listOf(b.left, b.right).forEachIndexed { i, view ->
            val other = data.topTracks.getOrNull(i + 1)
            view.isVisible = stack && other != null
            if (view.isVisible && other != null) image(view, data, other)
        }
    }

    private fun image(target: ImageView, data: Wrapped, track: RankedTrack) {
        val glide = Glide.with(this)
        val song = data.covers[track.id]
        val request = when {
            player == PlayerHistory.RETRO_YT -> glide.loadStreamingArtwork(
                StreamingArtwork("track:${track.id}", "https://i.ytimg.com/vi/${track.id}/mqdefault.jpg"))
            song != null -> glide.load(RetroGlideExtension.getSongModel(song)).songCoverOptions(song)
            else -> glide.load(R.drawable.default_audio_art)
        }
        request.centerCrop().placeholder(R.drawable.default_audio_art).error(R.drawable.default_audio_art).into(target)
    }

    private fun row(b: DialogWrappedBinding, data: Wrapped, title: String, value: Int, track: RankedTrack? = null) {
        val item = RowWrappedBinding.inflate(layoutInflater, b.rows, true)
        item.label.text = title
        item.amount.text = number.format(value)
        item.amount.setTextColor(b.art.sleeve.accent)
        item.image.isVisible = track != null
        item.rank.isVisible = track != null
        if (track != null) {
            image(item.image, data, track)
            item.rank.text = number.format(b.rows.childCount)
            item.root.contentDescription = getString(R.string.wrapped_ranking, b.rows.childCount, title, plays(value))
        }
    }

    private fun chart(b: DialogWrappedBinding, data: Wrapped) {
        val bars = LinearLayout(requireContext()).apply { gravity = android.view.Gravity.BOTTOM }
        val labels = LinearLayout(requireContext())
        val locale = resources.configuration.locales[0]
        val max = data.months.max().toFloat()
        data.months.forEachIndexed { i, count ->
            val height = maxOf(dp(2), (dp(126) * count / max).roundToInt())
            val bar = View(requireContext()).apply {
                setBackgroundColor(if (count == max.toInt()) b.art.sleeve.accent else 0x80ffffff.toInt())
                pivotY = height.toFloat()
            }
            bars.addView(bar, LinearLayout.LayoutParams(0, height, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
            labels.addView(TextView(requireContext()).apply {
                val month = Month.of(i + 1)
                text = month.getDisplayName(TextStyle.NARROW_STANDALONE, locale)
                contentDescription = getString(R.string.wrapped_month_plays,
                    month.getDisplayName(TextStyle.FULL_STANDALONE, locale), plays(count))
                gravity = android.view.Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 12f
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        b.rows.addView(bars, -1, dp(136))
        b.rows.addView(labels, -1, -2)
    }

    private fun frame(b: DialogWrappedBinding, data: Wrapped, page: Chapter, fraction: Float) {
        val entrance = (fraction * 7f).coerceIn(0f, 1f)
        val reveal = 1f - (1f - entrance) * (1f - entrance)
        b.art.phase = fraction
        (b.steps.getChildAt(model.index) as FrameLayout).getChildAt(0).scaleX = fraction
        b.chapter.alpha = .28f + .72f * reveal
        b.chapter.translationY = dp(30) * (1 - reveal)
        if (b.covers.isVisible) {
            b.record.rotation = -12f * (1f - reveal) + 4f * fraction
            val zoom = .8f + reveal * .2f + fraction * .045f
            b.record.scaleX = zoom
            b.record.scaleY = zoom
            b.left.rotation = -20f * reveal + 5f * fraction
            b.right.rotation = 20f * reveal - 5f * fraction
        }
        if (page == Chapter.TOTAL && b.wrappedMetric.tag != data.plays) {
            val count = (data.plays * (fraction * 4f).coerceAtMost(1f)).roundToInt()
            if (b.wrappedMetric.tag != count) {
                b.wrappedMetric.tag = count
                b.wrappedMetric.text = number.format(count)
            }
        } else if (page != Chapter.TOTAL && b.wrappedMetric.tag != null) b.wrappedMetric.tag = null
        if (page == Chapter.CALENDAR) {
            val bars = b.rows.getChildAt(0) as LinearLayout
            for (i in 0 until bars.childCount) bars.getChildAt(i).scaleY =
                (fraction * 6f - i * .085f).coerceIn(0f, 1f)
        } else for (i in 0 until b.rows.childCount) {
            val scale = (fraction * 7f - .18f * i).coerceIn(0f, 1f)
            b.rows.getChildAt(i).apply { alpha = scale; translationX = dp(42) * (1f - scale) }
        }
    }

    private fun startClock(b: DialogWrappedBinding, data: Wrapped, page: Chapter) {
        val timeline = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (page == Chapter.TRACKS || page == Chapter.ARTISTS) 9_000L else 7_000L
            interpolator = LinearInterpolator()
            addUpdateListener {
                model.fraction = it.animatedFraction
                frame(b, data, page, model.fraction)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animation === clock && isResumed && !reducedMotion) go(model.index + 1)
                }
            })
        }
        clock = timeline
        val restored = model.fraction
        timeline.start()
        timeline.currentPlayTime = (timeline.duration * restored).toLong()
        syncClock()
    }

    private fun stopClock() {
        val old = clock
        clock = null
        old?.removeAllListeners()
        old?.removeAllUpdateListeners()
        old?.cancel()
    }

    private fun syncClock() {
        val b = binding ?: return
        if (model.paused || holding || !isResumed || reducedMotion) clock?.pause() else clock?.resume()
        b.pause.setImageResource(if (model.paused) R.drawable.ic_play_arrow else R.drawable.ic_pause)
        b.pause.contentDescription = getString(if (model.paused) R.string.wrapped_play else R.string.wrapped_pause)
    }

    @SuppressLint("ClickableViewAccessibility") // Every gesture has an accessible button equivalent.
    private fun gestures(b: DialogWrappedBinding) {
        val slop = ViewConfiguration.get(requireContext()).scaledTouchSlop
        var startX = 0f
        var startY = 0f
        b.story.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    holding = true
                    syncClock()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holding = false
                    if (event.actionMasked == MotionEvent.ACTION_UP && story != null) {
                        val x = event.x - startX
                        val y = event.y - startY
                        when {
                            abs(x) > dp(48) && abs(x) > abs(y) * 1.3f -> go(model.index + if (x < 0) 1 else -1)
                            abs(x) < slop && abs(y) < slop && event.eventTime - event.downTime < 350L ->
                                go(model.index + if (event.x < v.width * .4f) -1 else 1)
                        }
                    }
                    syncClock()
                }
            }
            false
        }
    }

    private fun share(b: DialogWrappedBinding) {
        val image = poster ?: return
        val data = story ?: return
        b.share.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val context = requireContext().applicationContext
                val file = WrappedPoster.save(context, image, player, data.year)
                val uri = FileProvider.getUriForFile(context, context.packageName, file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    clipData = ClipData.newRawUri(null, uri)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (isResumed) startActivity(Intent.createChooser(send, getString(R.string.wrapped_share)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                context?.let { Toast.makeText(it, R.string.wrapped_share_error, Toast.LENGTH_SHORT).show() }
            } finally {
                b.share.isEnabled = true
            }
        }
    }
}
