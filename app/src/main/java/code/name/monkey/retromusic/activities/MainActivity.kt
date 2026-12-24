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

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowInsetsCompat
import androidx.navigation.contains
import androidx.navigation.ui.setupWithNavController
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.base.AbsCastActivity
import code.name.monkey.retromusic.extensions.*
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.helper.SearchQueryHelper.getSongs
import code.name.monkey.retromusic.interfaces.IScrollHelper
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.repository.PlaylistSongsLoader
import code.name.monkey.retromusic.service.MusicService
import code.name.monkey.retromusic.streaming.StreamingPlaybackService
import code.name.monkey.retromusic.streaming.StreamingMiniPlayer
import code.name.monkey.retromusic.streaming.StreamingSessionViewModel
import code.name.monkey.retromusic.fragments.streaming.StreamingPlayerSheet
import code.name.monkey.retromusic.fragments.streaming.StreamingFragment
import org.koin.androidx.viewmodel.ext.android.viewModel
import code.name.monkey.retromusic.util.AppRater
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.logE
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get

class MainActivity : AbsCastActivity() {
    private val streamingSession: StreamingSessionViewModel by viewModel()
    private var streamingMiniPlayer: StreamingMiniPlayer? = null
    private var openStreamingPlayerPending = false
    private var streamingKeyboardVisible = false
    companion object {
        const val TAG = "MainActivity"
        const val EXPAND_PANEL = "expand_panel"
        const val OPEN_RETRO_YT_SECTION = "retro_yt_section"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTaskDescriptionColorAuto()
        hideStatusBar()
        updateTabs()
        AppRater.appLaunched(this)

        setupNavigationController()
        streamingMiniPlayer = StreamingMiniPlayer(this, streamingSession, get(), get()).also {
            it.onDestinationChanged(findNavController(R.id.fragment_container).currentDestination?.id == R.id.streamingFragment)
        }
        openStreamingFromIntent(intent)

        WhatsNewFragment.showChangeLog(this)
    }

    private fun setupNavigationController() {
        val navController = findNavController(R.id.fragment_container)
        val navInflater = navController.navInflater
        val navGraph = navInflater.inflate(R.navigation.main_graph)

        val visibleCategories = PreferenceUtil.libraryCategory.filter { it.visible }
        val firstTab = visibleCategories.first().category.id
        if (!navGraph.contains(PreferenceUtil.lastTab) ||
            visibleCategories.none { it.category.id == PreferenceUtil.lastTab }) {
            PreferenceUtil.lastTab = firstTab
        }
        navGraph.setStartDestination(if (PreferenceUtil.rememberLastTab) PreferenceUtil.lastTab else firstTab)
        navController.graph = navGraph
        navigationView.setupWithNavController(navController)
        // Scroll Fragment to top
        navigationView.setOnItemReselectedListener {
            currentFragment(R.id.fragment_container).apply {
                if (this is StreamingFragment) openSection(StreamingFragment.SECTION_HOME)
                if (this is IScrollHelper) {
                    scrollToTop()
                }
            }
        }
        navController.addOnDestinationChangedListener { _, destination, _ ->
            if (destination.id == navGraph.startDestinationId) {
                currentFragment(R.id.fragment_container)?.enterTransition = null
            }
            when (destination.id) {
                R.id.action_home, R.id.action_song, R.id.action_album, R.id.action_artist, R.id.action_folder, R.id.action_playlist, R.id.action_genre, R.id.action_search -> {
                    // Save the last tab
                    if (PreferenceUtil.rememberLastTab) {
                        saveTab(destination.id)
                    }
                    // Show Bottom Navigation Bar
                    setBottomNavVisibility(visible = true, animate = true)
                }
                R.id.streamingFragment -> {
                    if (PreferenceUtil.rememberLastTab) saveTab(destination.id)
                    setBottomNavVisibility(visible = !streamingKeyboardVisible, hideBottomSheet = true)
                }
                R.id.playing_queue_fragment -> {
                    setBottomNavVisibility(visible = false, hideBottomSheet = true)
                }
                else -> setBottomNavVisibility(
                    visible = false,
                    animate = true
                ) // Hide Bottom Navigation Bar
            }
            streamingMiniPlayer?.onDestinationChanged(destination.id == R.id.streamingFragment)
        }
    }

    override fun onPlayerWindowInsetsChanged(insets: WindowInsetsCompat) {
        streamingKeyboardVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
        if (findNavController(R.id.fragment_container).currentDestination?.id == R.id.streamingFragment) {
            setBottomNavVisibility(visible = !streamingKeyboardVisible, hideBottomSheet = true)
        }
        streamingMiniPlayer?.onInsetsChanged(insets)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: android.content.SharedPreferences, key: String?) {
        super.onSharedPreferenceChanged(sharedPreferences, key)
        if (key == code.name.monkey.retromusic.ADAPTIVE_COLOR_APP) streamingMiniPlayer?.onAdaptiveColorChanged()
    }

    private fun saveTab(id: Int) {
        if (PreferenceUtil.libraryCategory.firstOrNull { it.category.id == id }?.visible == true) {
            PreferenceUtil.lastTab = id
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        openStreamingFromIntent(intent)
        val expand = intent?.extra<Boolean>(EXPAND_PANEL)?.value ?: false
        if (expand && PreferenceUtil.isExpandPanel) {
            fromNotification = true
            slidingPanel.bringToFront()
            expandPanel()
            intent?.removeExtra(EXPAND_PANEL)
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (openStreamingPlayerPending) {
            openStreamingPlayerPending = false
            streamingSession.connect()
            StreamingPlayerSheet.show(supportFragmentManager)
        }
    }

    private fun openStreamingFromIntent(intent: Intent?) {
        val launchIntent = intent ?: return
        if (launchIntent.getBooleanExtra(StreamingPlaybackService.OPEN_STREAMING_PLAYER, false)) {
            openStreamingPlayerPending = true
            launchIntent.removeExtra(StreamingPlaybackService.OPEN_STREAMING_PLAYER)
        }
        if (launchIntent.getBooleanExtra(StreamingPlaybackService.OPEN_STREAMING, false) ||
            launchIntent.hasExtra(OPEN_RETRO_YT_SECTION)) {
            val navController = findNavController(R.id.fragment_container)
            val requestedSection = launchIntent.getStringExtra(OPEN_RETRO_YT_SECTION)?.takeIf {
                it in setOf(StreamingFragment.SECTION_HOME, StreamingFragment.SECTION_SEARCH, StreamingFragment.SECTION_LIBRARY)
            }
            if (navController.currentDestination?.id != R.id.streamingFragment) {
                val arguments = Bundle().apply {
                    putString(StreamingFragment.ARG_SECTION, requestedSection ?: StreamingFragment.SECTION_HOME)
                }
                navController.navigate(R.id.streamingFragment, arguments)
            } else if (requestedSection != null) {
                (currentFragment(R.id.fragment_container) as? StreamingFragment)?.openSection(requestedSection)
            }
            launchIntent.removeExtra(StreamingPlaybackService.OPEN_STREAMING)
            launchIntent.removeExtra(OPEN_RETRO_YT_SECTION)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        intent ?: return
        handlePlaybackIntent(intent)
    }

    @Suppress("deprecation")
    private fun handlePlaybackIntent(intent: Intent) {
        lifecycleScope.launch(IO) {
            val uri: Uri? = intent.data
            val mimeType: String? = intent.type
            var handled = false
            if (intent.action != null &&
                intent.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
            ) {
                val songs: List<Song> = getSongs(intent.extras!!)
                if (MusicPlayerRemote.shuffleMode == MusicService.SHUFFLE_MODE_SHUFFLE) {
                    MusicPlayerRemote.openAndShuffleQueue(songs, true)
                } else {
                    MusicPlayerRemote.openQueue(songs, 0, true)
                }
                handled = true
            }
            if (uri != null && uri.toString().isNotEmpty()) {
                MusicPlayerRemote.playFromUri(this@MainActivity, uri)
                handled = true
            } else if (MediaStore.Audio.Playlists.CONTENT_TYPE == mimeType) {
                val id = parseLongFromIntent(intent, "playlistId", "playlist")
                if (id >= 0L) {
                    val position: Int = intent.getIntExtra("position", 0)
                    val songs: List<Song> = PlaylistSongsLoader.getPlaylistSongList(get(), id)
                    MusicPlayerRemote.openQueue(songs, position, true)
                    handled = true
                }
            } else if (MediaStore.Audio.Albums.CONTENT_TYPE == mimeType) {
                val id = parseLongFromIntent(intent, "albumId", "album")
                if (id >= 0L) {
                    val position: Int = intent.getIntExtra("position", 0)
                    val songs = libraryViewModel.albumById(id).songs
                    MusicPlayerRemote.openQueue(
                        songs,
                        position,
                        true
                    )
                    handled = true
                }
            } else if (MediaStore.Audio.Artists.CONTENT_TYPE == mimeType) {
                val id = parseLongFromIntent(intent, "artistId", "artist")
                if (id >= 0L) {
                    val position: Int = intent.getIntExtra("position", 0)
                    val songs: List<Song> = libraryViewModel.artistById(id).songs
                    MusicPlayerRemote.openQueue(
                        songs,
                        position,
                        true
                    )
                    handled = true
                }
            }
            if (handled) {
                setIntent(Intent())
            }
        }
    }

    private fun parseLongFromIntent(
        intent: Intent,
        longKey: String,
        stringKey: String,
    ): Long {
        var id = intent.getLongExtra(longKey, -1)
        if (id < 0) {
            val idString = intent.getStringExtra(stringKey)
            if (idString != null) {
                try {
                    id = idString.toLong()
                } catch (e: NumberFormatException) {
                    logE(e)
                }
            }
        }
        return id
    }
}
