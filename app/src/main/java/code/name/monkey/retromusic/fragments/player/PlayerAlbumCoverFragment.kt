/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package code.name.monkey.retromusic.fragments.player

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.animation.doOnEnd
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.viewpager.widget.ViewPager
import code.name.monkey.appthemehelper.util.ColorUtil
import code.name.monkey.appthemehelper.util.MaterialValueHelper
import code.name.monkey.retromusic.LYRICS_TYPE
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.SHOW_LYRICS
import code.name.monkey.retromusic.adapter.album.AlbumCoverPagerAdapter
import code.name.monkey.retromusic.adapter.album.AlbumCoverPagerAdapter.AlbumCoverFragment
import code.name.monkey.retromusic.databinding.FragmentPlayerAlbumCoverBinding
import code.name.monkey.retromusic.extensions.isColorLight
import code.name.monkey.retromusic.extensions.surfaceColor
import code.name.monkey.retromusic.fragments.NowPlayingScreen.*
import code.name.monkey.retromusic.fragments.base.AbsMusicServiceFragment
import code.name.monkey.retromusic.fragments.base.goToLyrics
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.helper.MusicProgressViewUpdateHelper
import code.name.monkey.retromusic.lyrics.CoverLrcView
import code.name.monkey.retromusic.model.lyrics.Lyrics
import code.name.monkey.retromusic.transform.CarousalPagerTransformer
import code.name.monkey.retromusic.transform.ParallaxPagerTransformer
import code.name.monkey.retromusic.util.CoverLyricsType
import code.name.monkey.retromusic.util.LyricUtil
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.color.MediaNotificationProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlayerAlbumCoverFragment : AbsMusicServiceFragment(R.layout.fragment_player_album_cover),
    ViewPager.OnPageChangeListener, MusicProgressViewUpdateHelper.Callback,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private var _binding: FragmentPlayerAlbumCoverBinding? = null
    private val binding get() = _binding!!
    private var callbacks: Callbacks? = null
    private var currentPosition: Int = 0
    private var syncingQueue = false
    private var colorRequestGeneration = 0L
    private var lyricsRequestGeneration = 0L
    private var lyricsJob: Job? = null
    private var lyricsVisibilityGeneration = 0L
    private val lyricsAnimators = mutableListOf<ObjectAnimator>()
    val viewPager get() = binding.viewPager

    private fun requestColor(position: Int) {
        val currentBinding = _binding ?: return
        val generation = ++colorRequestGeneration
        val adapter = currentBinding.viewPager.adapter as? AlbumCoverPagerAdapter ?: return
        if (position !in 0 until adapter.count) return
        adapter.receiveColor(object : AlbumCoverFragment.ColorReceiver {
            override fun onColorReady(color: MediaNotificationProcessor, request: Int) {
                if (_binding === currentBinding && generation == colorRequestGeneration && isAdded &&
                    currentPosition == request
                ) {
                    notifyColorChange(color)
                }
            }
        }, position)
    }
    private var progressViewUpdateHelper: MusicProgressViewUpdateHelper? = null

    private val lrcView: CoverLrcView get() = binding.lyricsView

    var lyrics: Lyrics? = null

    fun removeSlideEffect() {
        val currentBinding = _binding ?: return
        val owner = viewLifecycleOwnerLiveData.value ?: return
        val transformer = ParallaxPagerTransformer(R.id.player_image)
        transformer.setSpeed(0.3f)
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (_binding === currentBinding) currentBinding.viewPager.setPageTransformer(false, transformer)
            }
        }
    }

    private fun updateLyrics() {
        val currentBinding = _binding ?: return
        val owner = viewLifecycleOwnerLiveData.value ?: return
        val song = MusicPlayerRemote.currentSong
        val generation = ++lyricsRequestGeneration
        lyricsJob?.cancel()
        lyricsJob = owner.lifecycleScope.launch {
            val (lrcFile, embeddedLyrics) = withContext(Dispatchers.IO) {
                val file = LyricUtil.getSyncedLyricsFile(song)
                file to if (file == null) LyricUtil.getEmbeddedSyncedLyrics(song.data) else null
            }
            if (_binding !== currentBinding || generation != lyricsRequestGeneration ||
                MusicPlayerRemote.currentSong.id != song.id || MusicPlayerRemote.currentSong.data != song.data) return@launch
            // CoverLrcView owns its asynchronous parsing; its API and all view changes run on main.
            if (lrcFile != null) {
                currentBinding.lyricsView.loadLrc(lrcFile)
            } else if (embeddedLyrics != null) {
                currentBinding.lyricsView.loadLrc(embeddedLyrics)
            } else {
                currentBinding.lyricsView.reset()
                currentBinding.lyricsView.setLabel(context?.getString(R.string.no_lyrics_found))
            }
        }

    }

    override fun onUpdateProgressViews(progress: Int, total: Int) {
        _binding?.lyricsView?.updateTime(progress.toLong())
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentPlayerAlbumCoverBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)
        setupViewPager()
        progressViewUpdateHelper = MusicProgressViewUpdateHelper(this, 500, 1000)
        maybeInitLyrics()
        lrcView.apply {
            setDraggable(true) { time ->
                MusicPlayerRemote.seekTo(time.toInt())
                MusicPlayerRemote.resumePlaying()
                true
            }
            setOnClickListener {
                goToLyrics(requireActivity())
            }
        }
    }

    private fun setupViewPager() {
        binding.viewPager.overScrollMode = View.OVER_SCROLL_NEVER
        binding.viewPager.addOnPageChangeListener(this)
        val nps = PreferenceUtil.nowPlayingScreen

        if (nps == Full || nps == Classic || nps == Fit || nps == Gradient) {
            binding.viewPager.offscreenPageLimit = 2
        } else if (PreferenceUtil.isCarouselEffect) {
            val metrics = resources.displayMetrics
            val ratio = metrics.heightPixels.toFloat() / metrics.widthPixels.toFloat()
            binding.viewPager.clipToPadding = false
            val padding =
                if (ratio >= 1.777f) {
                    40
                } else {
                    100
                }
            binding.viewPager.setPadding(padding, 0, padding, 0)
            binding.viewPager.pageMargin = 0
            binding.viewPager.setPageTransformer(false, CarousalPagerTransformer(requireContext()))
        } else {
            binding.viewPager.offscreenPageLimit = 2
            binding.viewPager.setPageTransformer(
                true,
                PreferenceUtil.albumCoverTransform
            )
        }
    }

    override fun onResume() {
        super.onResume()
        maybeInitLyrics()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(this)
    }

    override fun onDestroyView() {
        colorRequestGeneration++
        lyricsRequestGeneration++
        lyricsVisibilityGeneration++
        lyricsJob?.cancel()
        lyricsJob = null
        lyricsAnimators.forEach { it.cancel() }
        lyricsAnimators.clear()
        context?.let { PreferenceManager.getDefaultSharedPreferences(it)
            .unregisterOnSharedPreferenceChangeListener(this) }
        _binding?.viewPager?.removeOnPageChangeListener(this)
        progressViewUpdateHelper?.stop()
        progressViewUpdateHelper = null
        _binding = null
        super.onDestroyView()
    }

    override fun onServiceConnected() {
        updatePlayingQueue()
        updateLyrics()
    }

    override fun onPlayingMetaChanged() {
        val currentBinding = _binding ?: return
        val position = MusicPlayerRemote.position
        if (position >= 0) {
            val adapter = currentBinding.viewPager.adapter as? AlbumCoverPagerAdapter
            if (adapter?.matchesSong(position, MusicPlayerRemote.currentSong) != true) {
                updatePlayingQueue()
            } else {
                syncingQueue = true
                try {
                    currentBinding.viewPager.setCurrentItem(position, false)
                    currentPosition = currentBinding.viewPager.currentItem
                    requestColor(currentPosition)
                } finally {
                    syncingQueue = false
                }
            }
        }
        updateLyrics()
    }

    override fun onQueueChanged() {
        updatePlayingQueue()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (_binding == null) return
        when (key) {
            SHOW_LYRICS -> {
                if (PreferenceUtil.showLyrics) {
                    maybeInitLyrics()
                } else {
                    showLyrics(false)
                    progressViewUpdateHelper?.stop()
                }
            }
            LYRICS_TYPE -> {
                maybeInitLyrics()
            }
        }
    }

    private fun setLRCViewColors(@ColorInt primaryColor: Int, @ColorInt secondaryColor: Int) {
        _binding?.lyricsView?.apply {
            setCurrentColor(primaryColor)
            setTimeTextColor(primaryColor)
            setTimelineColor(primaryColor)
            setNormalColor(secondaryColor)
            setTimelineTextColor(primaryColor)
        }
    }

    private fun showLyrics(visible: Boolean) {
        val currentBinding = _binding ?: return
        val generation = ++lyricsVisibilityGeneration
        lyricsAnimators.forEach { it.cancel() }
        lyricsAnimators.clear()
        currentBinding.coverLyrics.isVisible = false
        currentBinding.lyricsView.isVisible = false
        currentBinding.viewPager.isVisible = true
        val lyrics: View = if (PreferenceUtil.lyricsType == CoverLyricsType.REPLACE_COVER) {
            ObjectAnimator.ofFloat(currentBinding.viewPager, View.ALPHA, if (visible) 0F else 1F)
                .also { lyricsAnimators += it; it.start() }
            currentBinding.lyricsView
        } else {
            ObjectAnimator.ofFloat(currentBinding.viewPager, View.ALPHA, 1F)
                .also { lyricsAnimators += it; it.start() }
            currentBinding.coverLyrics
        }
        ObjectAnimator.ofFloat(lyrics, View.ALPHA, if (visible) 1F else 0F).apply {
            doOnEnd {
                if (_binding === currentBinding && generation == lyricsVisibilityGeneration) lyrics.isVisible = visible
            }
            lyricsAnimators += this
            start()
        }
    }

    private fun maybeInitLyrics() {
        if (_binding == null) return
        val nps = PreferenceUtil.nowPlayingScreen
        // Don't show lyrics container for below conditions
        if (lyricViewNpsList.contains(nps) && PreferenceUtil.showLyrics) {
            showLyrics(true)
            if (PreferenceUtil.lyricsType == CoverLyricsType.REPLACE_COVER) {
                progressViewUpdateHelper?.start()
            }
        } else {
            showLyrics(false)
            progressViewUpdateHelper?.stop()
        }
    }

    private fun updatePlayingQueue() {
        val currentBinding = _binding ?: return
        // Rebuilding/clamping a ViewPager dispatches onPageSelected too. Those callbacks
        // must not turn a queue refresh into a request to play an unrelated position.
        syncingQueue = true
        colorRequestGeneration++
        try {
            val queue = MusicPlayerRemote.playingQueue.toList()
            val adapter = currentBinding.viewPager.adapter
            val position = MusicPlayerRemote.position
            if (adapter is AlbumCoverPagerAdapter) {
                adapter.updateData(queue, currentBinding.viewPager.currentItem, position)
            } else {
                currentBinding.viewPager.adapter = AlbumCoverPagerAdapter(childFragmentManager, queue)
            }
            if (position in queue.indices) {
                currentBinding.viewPager.setCurrentItem(position, false)
                currentPosition = position
                requestColor(position)
            }
        } finally {
            syncingQueue = false
        }
    }

    override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {}

    override fun onPageSelected(position: Int) {
        if (_binding == null || syncingQueue) return
        currentPosition = position
        requestColor(position)
        if (position != MusicPlayerRemote.position &&
            position in MusicPlayerRemote.playingQueue.indices
        ) {
            MusicPlayerRemote.playSongAt(position)
        }
    }

    override fun onPageScrollStateChanged(state: Int) {
    }


    private fun notifyColorChange(color: MediaNotificationProcessor) {
        val currentBinding = _binding ?: return
        callbacks?.onColorChanged(color)
        if (_binding !== currentBinding || !isAdded) return
        val primaryColor = MaterialValueHelper.getPrimaryTextColor(
            requireContext(),
            surfaceColor().isColorLight
        )
        val secondaryColor = MaterialValueHelper.getSecondaryDisabledTextColor(
            requireContext(),
            surfaceColor().isColorLight
        )

        when (PreferenceUtil.nowPlayingScreen) {
            Flat, Normal, Material -> if (PreferenceUtil.isAdaptiveColor) {
                setLRCViewColors(color.primaryTextColor, color.secondaryTextColor)
            } else {
                setLRCViewColors(primaryColor, secondaryColor)
            }
            Color, Classic -> setLRCViewColors(color.primaryTextColor, color.secondaryTextColor)
            Blur -> setLRCViewColors(android.graphics.Color.WHITE, ColorUtil.withAlpha(android.graphics.Color.WHITE, 0.5f))
            else -> setLRCViewColors(primaryColor, secondaryColor)
        }
    }

    fun setCallbacks(listener: Callbacks) {
        callbacks = listener
    }

    interface Callbacks {

        fun onColorChanged(color: MediaNotificationProcessor)

        fun onFavoriteToggled()
    }

    companion object {
        val TAG: String = PlayerAlbumCoverFragment::class.java.simpleName
    }

    private val lyricViewNpsList =
        listOf(Blur, Classic, Color, Flat, Material, MD3, Normal, Plain, Simple)
}
