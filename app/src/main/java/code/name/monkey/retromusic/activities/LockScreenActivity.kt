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
package code.name.monkey.retromusic.activities

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.core.content.getSystemService
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import code.name.monkey.appthemehelper.util.VersionUtils
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.base.AbsMusicServiceActivity
import code.name.monkey.retromusic.databinding.ActivityLockScreenBinding
import code.name.monkey.retromusic.extensions.hideStatusBar
import code.name.monkey.retromusic.extensions.setTaskDescriptionColorAuto
import code.name.monkey.retromusic.extensions.whichFragment
import code.name.monkey.retromusic.fragments.player.lockscreen.LockScreenControlsFragment
import code.name.monkey.retromusic.glide.RetroGlideExtension
import code.name.monkey.retromusic.glide.RetroGlideExtension.asBitmapPalette
import code.name.monkey.retromusic.glide.RetroGlideExtension.songCoverOptions
import code.name.monkey.retromusic.glide.RetroMusicColoredTarget
import code.name.monkey.retromusic.glide.palette.BitmapPaletteWrapper
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.color.MediaNotificationProcessor
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.bumptech.glide.Glide
import com.bumptech.glide.request.transition.Transition

class LockScreenActivity : AbsMusicServiceActivity() {
    private lateinit var binding: ActivityLockScreenBinding
    private var fragment: LockScreenControlsFragment? = null
    private val unlockState = LockScreenUnlockState()
    private var legacyKeyguardHandoff = false
    private var albumArtTarget: RetroMusicColoredTarget? = null
    private var displayedSong: Song? = null
    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockScreenInit()
        binding = ActivityLockScreenBinding.inflate(layoutInflater)
        setContentView(binding.root)
        hideStatusBar()
        setTaskDescriptionColorAuto()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            getSystemService<PowerManager>()?.isPowerSaveMode != true) {
            val radius = 16f * resources.displayMetrics.density
            binding.ivBlurredAlbumArt.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        }

        fragment = whichFragment<LockScreenControlsFragment>(R.id.playback_controls_fragment)
        binding.root.apply {
            protectedControls = binding.playbackControlsFragment
            movingContent = binding.lockScreenContent
            onUnlock = ::requestUnlock
        }
        binding.slide.setOnClickListener { requestUnlock() }
        onBackPressedDispatcher.addCallback(this) { requestUnlock() }
        ViewCompat.setOnApplyWindowInsetsListener(binding.lockScreenContent) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.lockScreenContent)
    }

    private fun requestUnlock() {
        if (isFinishing || isDestroyed) return
        val keyguard = getSystemService<KeyguardManager>()
        when (unlockState.request(keyguard?.isKeyguardLocked == true)) {
            LockScreenUnlockState.Action.FINISH -> finish()
            LockScreenUnlockState.Action.WAIT -> Unit
            LockScreenUnlockState.Action.REQUEST_DISMISS -> {
                binding.root.unlockEnabled = false
                binding.slide.isEnabled = false
                binding.slide.setText(R.string.lock_screen_authenticating)
                if (VersionUtils.hasOreo()) {
                    // Destroying this activity here cancels the OS request and loses its callback.
                    keyguard?.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() {
                            if (!isFinishing && !isDestroyed) finish()
                        }

                        override fun onDismissCancelled() = restoreUnlock()
                        override fun onDismissError() = restoreUnlock()
                    })
                } else {
                    handOffToLegacyKeyguard()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun handOffToLegacyKeyguard() {
        // API 24–25 have no dismissal callback: expose the stock keyguard and let it authenticate.
        // The activity remains alive and only closes after the OS actually stops showing keyguard.
        legacyKeyguardHandoff = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
    }

    private fun restoreUnlock() {
        if (isFinishing || isDestroyed) return
        if (getSystemService<KeyguardManager>()?.isKeyguardLocked == false) {
            finish()
            return
        }
        unlockState.cancelled()
        binding.root.unlockEnabled = true
        binding.root.resetDrag()
        binding.slide.isEnabled = true
        binding.slide.setText(R.string.lock_screen_swipe_up)
    }

    override fun onResume() {
        super.onResume()
        finishAfterSystemUnlock()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, userPresentReceiver,
            IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (!PreferenceUtil.isLockScreen) finish()
    }

    override fun onStop() {
        unregisterReceiver(userPresentReceiver)
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) finishAfterSystemUnlock()
    }

    private fun finishAfterSystemUnlock() {
        if ((unlockState.isPending || legacyKeyguardHandoff) &&
            getSystemService<KeyguardManager>()?.isKeyguardLocked == false) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        legacyKeyguardHandoff = false
        lockScreenInit()
        restoreUnlock()
    }

    @Suppress("Deprecation")
    private fun lockScreenInit() {
        if (VersionUtils.hasOreoMR1()) {
            setShowWhenLocked(true)
            //setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                //          or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    override fun onPlayingMetaChanged() {
        super.onPlayingMetaChanged()
        updateSongs()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        updateSongs()
    }

    private fun updateSongs() {
        val song = MusicPlayerRemote.currentSong
        if (displayedSong == song) return
        displayedSong = song
        binding.ivBlurredAlbumArt.setImageDrawable(null)
        LiquidGlass.clearArtwork(binding.root)
        albumArtTarget?.let { Glide.with(this).clear(it) }
        val target = object : RetroMusicColoredTarget(binding.image) {
            override fun onResourceReady(resource: BitmapPaletteWrapper, transition: Transition<in BitmapPaletteWrapper>?) {
                if (isDestroyed || displayedSong != song || albumArtTarget !== this) return
                super.onResourceReady(resource, transition)
                binding.ivBlurredAlbumArt.setImageBitmap(resource.bitmap)
                LiquidGlass.setArtworkBitmap(binding.root, resource.bitmap)
            }

            override fun onLoadCleared(placeholder: Drawable?) {
                clearBackdrop()
                super.onLoadCleared(placeholder)
            }

            override fun onLoadFailed(errorDrawable: Drawable?) {
                clearBackdrop()
                super.onLoadFailed(errorDrawable)
            }

            private fun clearBackdrop() {
                if (albumArtTarget !== this) return
                binding.ivBlurredAlbumArt.setImageDrawable(null)
                LiquidGlass.clearArtwork(binding.root)
            }

            override fun onColorReady(colors: MediaNotificationProcessor) {
                if (!isDestroyed && displayedSong == song) fragment?.setColor(colors)
            }
        }
        albumArtTarget = target
        Glide.with(this)
            .asBitmapPalette()
            .songCoverOptions(song)
            .load(RetroGlideExtension.getSongModel(song))
            .dontAnimate()
            .into(target)
    }

    override fun onDestroy() {
        binding.ivBlurredAlbumArt.setImageDrawable(null)
        LiquidGlass.clearArtwork(binding.root)
        albumArtTarget?.let { Glide.with(this).clear(it) }
        albumArtTarget = null
        binding.root.onUnlock = null
        super.onDestroy()
    }
}
