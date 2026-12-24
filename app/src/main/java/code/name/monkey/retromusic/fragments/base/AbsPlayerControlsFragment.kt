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
package code.name.monkey.retromusic.fragments.base

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.graphics.PorterDuff
import android.os.Bundle
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.core.view.isVisible
import androidx.fragment.app.commit
import androidx.fragment.app.replace
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.extensions.setPlaybackProgress
import code.name.monkey.retromusic.extensions.whichFragment
import code.name.monkey.retromusic.fragments.MusicSeekSkipTouchListener
import code.name.monkey.retromusic.fragments.other.VolumeFragment
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.helper.MusicProgressViewUpdateHelper
import code.name.monkey.retromusic.helper.PlaybackProgress
import code.name.monkey.retromusic.helper.PlaybackSeekSession
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.service.MusicService
import code.name.monkey.retromusic.util.MusicUtil
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.color.MediaNotificationProcessor
import com.google.android.material.slider.Slider

/**
 * Created by hemanths on 24/09/17.
 */

abstract class AbsPlayerControlsFragment(@LayoutRes layout: Int) : AbsMusicServiceFragment(layout),
    MusicProgressViewUpdateHelper.Callback {

    protected abstract fun show()

    protected abstract fun hide()

    abstract fun setColor(color: MediaNotificationProcessor)

    var lastPlaybackControlsColor: Int = 0

    var lastDisabledPlaybackControlsColor: Int = 0

    private val seekSession = PlaybackSeekSession<Pair<Song, Int>>()

    private val seekingTrack get() = MusicPlayerRemote.currentSong to MusicPlayerRemote.position

    open val progressSlider: Slider? = null

    open val seekBar: SeekBar? = null

    abstract val shuffleButton: ImageButton

    abstract val repeatButton: ImageButton

    open val nextButton: ImageButton? = null

    open val previousButton: ImageButton? = null

    open val songTotalTime: TextView? = null

    open val songCurrentProgress: TextView? = null

    private var progressAnimator: ObjectAnimator? = null

    private val sliderChangeListener = Slider.OnChangeListener { _, value, fromUser ->
        if (value.isFinite()) onProgressChange(value.toInt(), fromUser)
    }

    private val sliderTouchListener = object : Slider.OnSliderTouchListener {
        override fun onStartTrackingTouch(slider: Slider) = onStartTrackingTouch()

        override fun onStopTrackingTouch(slider: Slider) = onStopTrackingTouch(slider.value)
    }

    override fun onUpdateProgressViews(progress: Int, total: Int) {
        val state = PlaybackProgress.from(progress, total)
        if (seekBar == null) {
            progressSlider?.setPlaybackProgress(state)
        } else {
            progressAnimator?.cancel()
            seekBar?.max = state.durationMillis
            seekBar?.isEnabled = state.canSeek

            if (seekSession.isSeeking || !state.canSeek) {
                seekBar?.progress = state.positionMillis
            } else if (seekBar?.progress != state.positionMillis) {
                progressAnimator =
                    ObjectAnimator.ofInt(seekBar, "progress", state.positionMillis).apply {
                        duration = SLIDER_ANIMATION_TIME
                        interpolator = LinearInterpolator()
                        start()
                    }

            }
        }
        val durationText = MusicUtil.getReadableDurationString(state.durationMillis.toLong())
        val positionText = MusicUtil.getReadableDurationString(state.positionMillis.toLong())
        // Even collapsed controls receive progress ticks. Identical text must not invalidate
        // the window's live backdrop while playback is paused.
        songTotalTime?.let { if (it.text.toString() != durationText) it.text = durationText }
        songCurrentProgress?.let { if (it.text.toString() != positionText) it.text = positionText }
    }

    private fun setUpProgressSlider() {
        progressSlider?.addOnChangeListener(sliderChangeListener)
        progressSlider?.addOnSliderTouchListener(sliderTouchListener)

        seekBar?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                onProgressChange(progress, fromUser)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                onStartTrackingTouch()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                onStopTrackingTouch((seekBar?.progress ?: 0).toFloat())
            }
        })
    }

    private fun onProgressChange(value: Int, fromUser: Boolean) {
        if (fromUser) {
            val duration = MusicPlayerRemote.songDurationMillis
            if (seekSession.isSeeking && !seekSession.isValidFor(seekingTrack, duration)) {
                seekSession.cancel()
                refreshProgress()
            } else {
                onUpdateProgressViews(value, duration)
            }
        }
    }

    private fun onStartTrackingTouch() {
        if (seekSession.begin(seekingTrack, MusicPlayerRemote.songDurationMillis)) {
            progressViewUpdateHelper.stop()
            progressAnimator?.cancel()
        } else {
            refreshProgress()
        }
    }

    private fun onStopTrackingTouch(value: Float) {
        val track = seekingTrack
        seekSession.finish(value, track, MusicPlayerRemote.songDurationMillis)
            ?.let { MusicPlayerRemote.seekTo(it, track.first, track.second) }
        refreshProgress()
    }

    private fun refreshProgress() {
        if (isResumed) progressViewUpdateHelper.start()
    }

    override fun onPlayingMetaChanged() {
        super.onPlayingMetaChanged()
        seekSession.cancel()
        progressAnimator?.cancel()
        refreshProgress()
    }

    override fun onQueueChanged() {
        super.onQueueChanged()
        seekSession.cancel()
        refreshProgress()
    }

    override fun onServiceDisconnected() {
        super.onServiceDisconnected()
        seekSession.cancel()
        progressAnimator?.cancel()
        onUpdateProgressViews(0, 0)
    }

    private lateinit var progressViewUpdateHelper: MusicProgressViewUpdateHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        progressViewUpdateHelper = MusicProgressViewUpdateHelper(this)
        if (PreferenceUtil.circlePlayButton) {
            requireContext().theme.applyStyle(R.style.CircleFABOverlay, true)
        } else {
            requireContext().theme.applyStyle(R.style.RoundedFABOverlay, true)
        }
    }

    fun View.showBounceAnimation() {
        clearAnimation()
        scaleX = 0.9f
        scaleY = 0.9f
        isVisible = true
        pivotX = (width / 2).toFloat()
        pivotY = (height / 2).toFloat()

        animate().setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .scaleX(1.1f)
            .scaleY(1.1f)
            .withEndAction {
                animate().setDuration(200)
                    .setInterpolator(AccelerateInterpolator())
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .start()
            }
            .start()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        hideVolumeIfAvailable()
    }

    override fun onStart() {
        super.onStart()
        setUpProgressSlider()
        setUpPrevNext()
        setUpShuffleButton()
        setUpRepeatButton()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setUpPrevNext() {
        nextButton?.setOnTouchListener(MusicSeekSkipTouchListener(requireActivity(), true))
        previousButton?.setOnTouchListener(MusicSeekSkipTouchListener(requireActivity(), false))
    }

    private fun setUpShuffleButton() {
        shuffleButton.setOnClickListener { MusicPlayerRemote.toggleShuffleMode() }
    }

    private fun setUpRepeatButton() {
        repeatButton.setOnClickListener { MusicPlayerRemote.cycleRepeatMode() }
    }

    fun updatePrevNextColor() {
        nextButton?.setColorFilter(lastPlaybackControlsColor, PorterDuff.Mode.SRC_IN)
        previousButton?.setColorFilter(lastPlaybackControlsColor, PorterDuff.Mode.SRC_IN)
    }

    fun updateShuffleState() {
        shuffleButton.setColorFilter(
            when (MusicPlayerRemote.shuffleMode) {
                MusicService.SHUFFLE_MODE_SHUFFLE -> lastPlaybackControlsColor
                else -> lastDisabledPlaybackControlsColor
            }, PorterDuff.Mode.SRC_IN
        )
    }

    fun updateRepeatState() {
        when (MusicPlayerRemote.repeatMode) {
            MusicService.REPEAT_MODE_NONE -> {
                repeatButton.setImageResource(R.drawable.ic_repeat)
                repeatButton.setColorFilter(
                    lastDisabledPlaybackControlsColor,
                    PorterDuff.Mode.SRC_IN
                )
            }
            MusicService.REPEAT_MODE_ALL -> {
                repeatButton.setImageResource(R.drawable.ic_repeat)
                repeatButton.setColorFilter(
                    lastPlaybackControlsColor,
                    PorterDuff.Mode.SRC_IN
                )
            }
            MusicService.REPEAT_MODE_THIS -> {
                repeatButton.setImageResource(R.drawable.ic_repeat_one)
                repeatButton.setColorFilter(
                    lastPlaybackControlsColor,
                    PorterDuff.Mode.SRC_IN
                )
            }
        }
    }

    protected var volumeFragment: VolumeFragment? = null

    private fun hideVolumeIfAvailable() {
        if (PreferenceUtil.isVolumeVisibilityMode) {
            childFragmentManager.commit {
                replace<VolumeFragment>(R.id.volumeFragmentContainer)
            }
            childFragmentManager.executePendingTransactions()
        }
        volumeFragment = whichFragment(R.id.volumeFragmentContainer)
    }

    override fun onResume() {
        super.onResume()
        progressViewUpdateHelper.start()
    }

    override fun onPause() {
        super.onPause()
        seekSession.cancel()
        progressAnimator?.cancel()
        progressViewUpdateHelper.stop()
    }

    override fun onStop() {
        progressSlider?.removeOnChangeListener(sliderChangeListener)
        progressSlider?.removeOnSliderTouchListener(sliderTouchListener)
        seekBar?.setOnSeekBarChangeListener(null)
        super.onStop()
    }

    override fun onDestroyView() {
        seekSession.cancel()
        progressAnimator?.cancel()
        progressAnimator = null
        progressViewUpdateHelper.stop()
        super.onDestroyView()
    }

    companion object {
        const val SLIDER_ANIMATION_TIME: Long = 400
    }
}
