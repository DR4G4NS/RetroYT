package code.name.monkey.retromusic.streaming

import android.app.PendingIntent
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.media.audiofx.AudioEffect
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.BuildConfig
import code.name.monkey.retromusic.activities.MainActivity
import code.name.monkey.retromusic.service.MusicService
import code.name.monkey.retromusic.streaming.account.GmsCoreCompanion
import code.name.monkey.retromusic.streaming.account.YouTubeMixCursor
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import org.koin.android.ext.android.inject
import org.koin.android.ext.android.getKoin
import java.io.IOException

/** Native queue, audio focus, Bluetooth/lock-screen controls and foreground playback. */
@OptIn(UnstableApi::class)
class StreamingPlaybackService : MediaSessionService() {
    private val equalizer: RetroEqualizer by inject()
    private val repository: StreamingRepository by inject()
    private val settings: StreamingSettings by inject()
    private val mediaCache: StreamingPlaybackCache by inject()
    private val library: StreamingLibraryRepository by inject()
    private val account: GmsCoreCompanion by inject()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaSession: MediaSession? = null
    private var sessionArtwork: StreamingSessionBitmapLoader? = null
    private var player: ExoPlayer? = null
    private var restoreJob: Job? = null
    private var persistJob: Job? = null
    private var periodicSaveJob: Job? = null
    private var lastCheckpointMs = 0L
    private var prewarmJob: Job? = null
    private data class Prewarm(val entry: String, val id: String, val quality: StreamingQuality)
    private var prewarmKey: Prewarm? = null
    private var startupStartedAtMs = 0L
    private var shuffleMode = StreamingShuffleMode.OFF
    private var shuffleSeed = 0L
    private var shuffleJob: Job? = null
    private var shuffleGeneration = 0L
    private var shuffleWasChanged = false
    private var newShuffleQueue = true
    private var pendingShuffleOrder: List<Int>? = null
    private var pendingShuffleTracks: List<StreamingTrack>? = null
    private var shuffleQueueTracks: List<StreamingTrack> = emptyList()
    private var shuffleQueueWindows: List<Any> = emptyList()
    private var appliedShuffleTracks: List<StreamingTrack> = emptyList()
    private var shuffleWindowOrder: List<Any> = emptyList()
    private var shuffleCurrentWindow: Any? = null
    private var shuffleNextWindows: List<Any> = emptyList()
    private val playNextRequests = ArrayList<String>()
    private var queueFeed: StreamingQueueFeed? = null
    private var queueFeedJob: Job? = null
    private var queueFeedGeneration = 0L
    private var queueFeedLoading = false
    private var queueFeedFailed = false
    private var queueFeedChanged = false
    private var queueFeedRetryAtMs = 0L
    private val autoplayHistory = LinkedHashSet<String>()
    private val autoplaySeeds = LinkedHashSet<String>()
    private val autoplayRandom = java.util.Random()
    private var videoEnabled = false
    @Volatile private var activeEntry: String? = null
    private var requestedVideoEntry: String? = null
    private var versionRestartEntry: String? = null
    private var bufferStartedMs = 0L
    private var bufferCause = ""
    private var stablePlayingSince = 0L
    private var advanceJob: Job? = null
    private var measuredEntry: String? = null
    private var preloadAllowed = false
    @Volatile private var offline = false
    private var metered = true
    private var unmeteredWifi = false
    @Volatile private var fullyBufferedForPreload = false
    private val videoSourceEntries = HashSet<String>()
    private data class RemovedQueueEntry(val item: MediaItem, val physicalOrder: List<String>,
                                         val playbackOrder: List<String>)
    private val removedQueueEntries = LinkedHashMap<String, RemovedQueueEntry>()
    private var videoFailedTrackId: String? = null
    private var appliedQuality: StreamingQuality? = null
    private var appliedQualitySelection: StreamingQuality? = null
    private var appliedDataSaver = false
    @Volatile private var adaptiveQualityCap: StreamingQuality? = null
    @Volatile private var sourceQuality = StreamingQuality.DATA_SAVER
    @Volatile private var bufferProfile = streamingBufferProfile(metered = true, saving = true)
    private var rebufferJob: Job? = null
    private var hasPlayedCurrentTrack = false
    private var seekingUntilMs = 0L
    private val recentRebuffers = ArrayDeque<Long>()
    private var lastAdaptiveChangeMs = 0L
    private var currentNetwork: Network? = null
    private var connectivity: ConnectivityManager? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainHandler.post {
                if (currentNetwork != null && currentNetwork != network) adaptiveQualityCap = null
                currentNetwork = network
                refreshQualityPolicy()
                recoverNetworkPlayback(network)
            }
        }
        override fun onLost(network: Network) {
            mainHandler.post {
                if (currentNetwork == network) currentNetwork = null
                refreshQualityPolicy()
            }
        }
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            mainHandler.post {
                refreshQualityPolicy()
                // onAvailable often arrives before captive-portal validation. Recheck when
                // this network actually gains internet access instead of leaving playback stuck.
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    recoverNetworkPlayback(network)
                }
            }
        }
    }
    private val restrictionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED) refreshQualityPolicy()
        }
    }
    private val restoreGate = StreamingQueueRestoreGate()
    @Volatile private var resolutionGeneration = 0L
    private var canPersistPlayback = false
    private var heldPlayback: StreamingPlaybackHandoff? = null
    private var resolvedAudio: ResolvedStreamingAudio? = null
    private val resolvedMetadata = object : LinkedHashMap<String, ResolvedStreamingAudio>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedStreamingAudio>?): Boolean =
            size > 32
    }
    private var recordedTrackId: String? = null
    private var effectsSessionId = C.AUDIO_SESSION_ID_UNSET
    private var sleepAtMs = 0L
    private val sleepTimer = Runnable {
        player?.pause()
        sleepAtMs = 0L
        publishDetails()
    }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(2402)
            .setChannelId("retro_streaming_playback")
            .setChannelName(R.string.streaming_title)
            .build().apply { setSmallIcon(R.drawable.ic_notification) })
        val upstreamFactory = DefaultDataSource.Factory(this,
            OkHttpDataSource.Factory(StreamingHttpClient.audio)
                .setUserAgent(NewPipeDownloader.USER_AGENT))
        val localSourceFactory = ProgressiveMediaSource.Factory(upstreamFactory)
        val sourceFactory = object : MediaSource.Factory by localSourceFactory {
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val entry = requireNotNull(mediaItem.queueEntryId())
                if (mediaItem.localConfiguration?.uri?.scheme == "content") {
                    return localSourceFactory.createMediaSource(mediaItem)
                }
                val withVideo = videoEnabled && entry == requestedVideoEntry
                if (withVideo) videoSourceEntries.add(entry) else videoSourceEntries.remove(entry)
                val token = mediaItem.localConfiguration?.customCacheKey
                fun branch(kind: String): MediaSource = ProgressiveMediaSource.Factory(DataSource.Factory {
                    StreamingRenditionDataSource(upstreamFactory, mediaCache, repository, mediaItem.mediaId,
                        entry, kind, withVideo, ::effectivePlaybackQuality, { activeEntry == entry }, { offline }) { audio ->
                        mainHandler.post {
                            if (entry == activeEntry && player?.currentMediaItem?.localConfiguration?.customCacheKey != token)
                                return@post
                            if (audio.quality != effectivePlaybackQuality() && entry != activeEntry) return@post
                            resolvedMetadata[mediaItem.mediaId] = audio
                            if (activeEntry == entry) {
                                resolvedAudio = audio
                                publishDetails()
                            }
                        }
                    }
                }).setContinueLoadingCheckIntervalBytes(128 * 1024)
                    .setLoadErrorHandlingPolicy(StreamingLoadErrorPolicy()).createMediaSource(mediaItem)
                val audio = branch("audio")
                return if (withVideo) MergingMediaSource(true, audio,
                    FilteringMediaSource(branch("video"), C.TRACK_TYPE_VIDEO)) else audio
            }
        }
        val exoPlayer = ExoPlayer.Builder(this, RetroEqualizerRenderers(this, equalizer))
            .setMediaSourceFactory(sourceFactory)
            .setLoadControl(StreamingLoadControl({ fullyBufferedForPreload }) { bufferProfile })
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        exoPlayer.addAnalyticsListener(StreamingAnalytics())
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) {
                    startupStartedAtMs = SystemClock.elapsedRealtime()
                    settings.setStreamingPreferred(true)
                    MusicService.pauseForStreamingPlayback()
                } else {
                    startupStartedAtMs = 0L
                    finishBuffer()
                    cancelPrewarm()
                    cancelQueueFeedLoad()
                    restoreGate.paused()
                    rebufferJob?.cancel()
                }
                configureNativePreload(exoPlayer)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val entry = mediaItem?.queueEntryId()
                if (entry != activeEntry || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    finishBuffer()
                    if (adaptiveQualityCap != null && stablePlayingSince > 0 &&
                        SystemClock.elapsedRealtime() - stablePlayingSince >= 60_000L) {
                        adaptiveQualityCap = when (adaptiveQualityCap) {
                            StreamingQuality.DATA_SAVER -> StreamingQuality.HIGH
                            else -> null
                        }
                        refreshQualityPolicy()
                    }
                    stablePlayingSince = 0
                    rebufferJob?.cancel()
                    hasPlayedCurrentTrack = exoPlayer.isPlaying
                    recentRebuffers.clear()
                    versionRestartEntry = null
                    recordedTrackId = null
                    activeEntry = entry
                    measuredEntry = null
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) StreamingTiming.begin(entry, "auto")
                    StreamingTiming.event(entry, "transition reason=$reason")
                    if (exoPlayer.isPlaying) stablePlayingSince = SystemClock.elapsedRealtime()
                }
                if (mediaItem?.mediaId != videoFailedTrackId) videoFailedTrackId = null
                cancelUnusedPrewarm(entry)
                if (videoEnabled && mediaItem != null && mediaItem.localConfiguration?.uri?.scheme != "content" &&
                    entry !in videoSourceEntries) mainHandler.post {
                    if (videoEnabled && entry == player?.currentMediaItem?.queueEntryId() && entry !in videoSourceEntries)
                        reopenPlaybackSources()
                }
                startupStartedAtMs = if (mediaItem != null) SystemClock.elapsedRealtime() else 0L
                resolvedAudio = mediaItem?.mediaId?.let(resolvedMetadata::get)
                publishDetails()
                recordCurrentTrack()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                configureNativePreload(exoPlayer)
                if (isPlaying) {
                    hasPlayedCurrentTrack = true
                    stablePlayingSince = SystemClock.elapsedRealtime()
                    rebufferJob?.cancel()
                    if (startupStartedAtMs != 0L) {
                        traceStreamingTiming("playing startup_ms=${SystemClock.elapsedRealtime() - startupStartedAtMs}")
                        startupStartedAtMs = 0L
                    }
                    recordCurrentTrack()
                    updatePrewarm()
                    updateQueueFeed()
                } else if (exoPlayer.playWhenReady) cancelUnusedPrewarm() else cancelPrewarm()
                if (!isPlaying) stablePlayingSince = 0
                periodicSaveJob?.cancel()
                periodicSaveJob = if (isPlaying) serviceScope.launch {
                    while (isActive) {
                        delay(1_000L)
                        configureNativePreload(exoPlayer)
                        updatePrewarm()
                        if (SystemClock.elapsedRealtime() - lastCheckpointMs < 15_000L) continue
                        lastCheckpointMs = SystemClock.elapsedRealtime()
                        persistPlayback()
                        updateQueueFeed()
                    }
                } else null
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) {
                    bufferStartedMs = SystemClock.elapsedRealtime()
                    bufferCause = when {
                        bufferStartedMs < seekingUntilMs -> "seek_or_source_change"
                        hasPlayedCurrentTrack -> "rebuffer"
                        else -> "startup"
                    }
                    watchRebuffer()
                } else {
                    finishBuffer()
                    rebufferJob?.cancel()
                }
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo,
                                                 newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                    // A user scrub is not evidence of poor bandwidth.
                    seekingUntilMs = SystemClock.elapsedRealtime() + 5_000L
                    rebufferJob?.cancel()
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                closeEffectsSession()
                effectsSessionId = audioSessionId
                if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                    sendBroadcast(Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                        .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
                        .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                        .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC))
                }
                publishDetails()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                configureNativePreload(exoPlayer)
                if (player.isPlaying && activeEntry != measuredEntry && StreamingTiming.enabled()) {
                    val entry = activeEntry
                    measuredEntry = entry
                    advanceJob?.cancel()
                    advanceJob = serviceScope.launch {
                        val initial = player.currentPosition
                        while (player.isPlaying && entry == activeEntry && player.currentPosition <= initial) delay(30)
                        if (entry == activeEntry && player.isPlaying) {
                            StreamingTiming.event(entry, "position_advanced")
                            val pss = withContext(Dispatchers.IO) { android.os.Debug.getPss() }
                            StreamingTiming.event(entry, "pss_kib=$pss")
                        }
                    }
                }
                // A buffered transition can keep isPlaying=true without another is-playing event.
                if (player.isPlaying && startupStartedAtMs != 0L) {
                    hasPlayedCurrentTrack = true
                    traceStreamingTiming("playing startup_ms=${SystemClock.elapsedRealtime() - startupStartedAtMs}")
                    startupStartedAtMs = 0L
                }
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                    persistPlayback()
                    updatePrewarm()
                }
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) updateShuffleOrder()
                shuffleCurrentWindow = player.currentTimeline.takeUnless { it.isEmpty }
                    ?.getWindow(player.currentMediaItemIndex, Timeline.Window())?.uid
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) {
                    if (player.mediaItemCount == 0) setQueueFeed(null)
                    else updateQueueFeed()
                }
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                    val liveEntries = queueEntryIds().toHashSet()
                    videoSourceEntries.retainAll(liveEntries)
                    publishDetails()
                }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                // Standard controllers still get meaningful two-state shuffle commands.
                if (!shuffleModeEnabled && shuffleMode != StreamingShuffleMode.OFF) {
                    applyShuffleMode(StreamingShuffleMode.OFF)
                } else if (shuffleModeEnabled && shuffleMode == StreamingShuffleMode.OFF) {
                    applyShuffleMode(StreamingShuffleMode.RANDOM)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelPrewarm()
                // A user retry resolves a fresh URL, also after network failures or expiry.
                exoPlayer.currentMediaItem?.mediaId?.let {
                    repository.invalidate(it)
                    resolvedMetadata.remove(it)
                }
                resolvedAudio = null
                val causes = generateSequence<Throwable>(error) { it.cause }.take(16).toList()
                val entry = exoPlayer.currentMediaItem?.queueEntryId()
                val videoDecoder = (error as? androidx.media3.exoplayer.ExoPlaybackException)
                    ?.rendererFormat?.sampleMimeType?.startsWith("video/") == true
                val changed = causes.any { it is StreamingRenditionChanged }
                val failedVideo = causes.any { it is StreamingVideoFailure } || videoDecoder
                val cause = when {
                    changed -> "rendition_changed"
                    causes.any { it is StreamingUrlExpired } -> "url_expired"
                    causes.any { it is StreamingException && it.failure == StreamingFailure.UNAVAILABLE } -> "unavailable"
                    error.isNetworkFailure() -> "network"
                    error.errorCode in 4001..4999 -> "decoder"
                    else -> "source"
                }
                StreamingTiming.event(entry, "error cause=$cause code=${error.errorCode} video_branch=$failedVideo")
                if (changed && entry != null && versionRestartEntry != entry) {
                    versionRestartEntry = entry
                    reopenPlaybackSources()
                } else if (videoEnabled && failedVideo) {
                    videoFailedTrackId = exoPlayer.currentMediaItem?.mediaId
                    applyVideoEnabled(false)
                    reopenPlaybackSources()
                }
                publishDetails()
            }
        })
        player = exoPlayer
        val activityIntent = Intent(this, MainActivity::class.java)
            .putExtra(OPEN_STREAMING, true)
            .putExtra(OPEN_STREAMING_PLAYER, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val bitmapLoader = StreamingSessionBitmapLoader(this)
        sessionArtwork = bitmapLoader
        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setBitmapLoader(bitmapLoader)
            .setSessionActivity(PendingIntent.getActivity(
                this, 42, activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            ))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    if (controller.packageName != packageName && !controller.isTrusted) {
                        return MediaSession.ConnectionResult.reject()
                    }
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    if (controller.packageName == packageName) {
                        commands.add(StreamingSessionCommands.SET_QUALITY)
                            .add(StreamingSessionCommands.SET_SHUFFLE_MODE)
                            .add(StreamingSessionCommands.SET_SLEEP_TIMER)
                            .add(StreamingSessionCommands.CLEAR_CACHE)
                            .add(StreamingSessionCommands.RETRY_QUEUE_FEED)
                            .add(StreamingSessionCommands.GET_DETAILS)
                            .add(StreamingSessionCommands.SET_VIDEO_ENABLED)
                            .add(StreamingSessionCommands.MOVE_QUEUE_ENTRY)
                            .add(StreamingSessionCommands.REMOVE_QUEUE_ENTRY)
                            .add(StreamingSessionCommands.RESTORE_QUEUE_ENTRY)
                            .add(StreamingSessionCommands.PLAY_QUEUE_ENTRY)
                    }
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands.build())
                        .setSessionExtras(details())
                        .build()
                }

                override fun onPlayerCommandRequest(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommand: Int
                ): Int {
                    // ExoPlayer.stop() can retain playWhenReady: STOP must still cancel a
                    // media-button resume that arrived while the saved queue was loading.
                    if (playerCommand == Player.COMMAND_STOP) restoreGate.paused()
                    if (playerCommand == Player.COMMAND_CHANGE_MEDIA_ITEMS ||
                        playerCommand == Player.COMMAND_SET_MEDIA_ITEM) {
                        heldPlayback = null
                        restoreGate.queueChanged()
                        canPersistPlayback = true
                    }
                    if (playerCommand in listOf(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_TO_NEXT,
                            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) {
                        val current = session.player
                        val target = when (playerCommand) {
                            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> current.nextMediaItemIndex
                            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> current.previousMediaItemIndex
                            else -> current.currentMediaItemIndex
                        }
                        if (target in 0 until current.mediaItemCount && (playerCommand != Player.COMMAND_PLAY_PAUSE ||
                            !current.playWhenReady)) {
                            measuredEntry = null
                            val origin = if (controller.packageName == packageName) "player_control" else "media_control"
                            StreamingTiming.resume(current.getMediaItemAt(target).queueEntryId(), origin)
                        }
                    }
                    return SessionResult.RESULT_SUCCESS
                }

                override fun onPlayerInteractionFinished(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommands: Player.Commands
                ) {
                    // Clearing an already-empty player during initial load may emit no timeline
                    // event. Persist that explicit clear so the disk queue cannot return later.
                    if (playerCommands.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS) ||
                        playerCommands.contains(Player.COMMAND_SET_MEDIA_ITEM)) {
                        if (session.player.mediaItemCount == 0) {
                            setQueueFeed(null)
                            removedQueueEntries.clear()
                        }
                        persistPlayback()
                    }
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): ListenableFuture<SessionResult> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    if (customCommand.customAction in setOf(
                            StreamingSessionCommands.MOVE_QUEUE_ENTRY.customAction,
                            StreamingSessionCommands.REMOVE_QUEUE_ENTRY.customAction,
                            StreamingSessionCommands.RESTORE_QUEUE_ENTRY.customAction,
                            StreamingSessionCommands.PLAY_QUEUE_ENTRY.customAction)) {
                        return Futures.immediateFuture(editQueue(customCommand, args))
                    }
                    val result = when (customCommand.customAction) {
                        StreamingSessionCommands.SET_SHUFFLE_MODE.customAction -> {
                            val mode = StreamingShuffleMode.fromName(args.getString(StreamingSessionCommands.KEY_SHUFFLE_MODE))
                            if (mode == null) SessionError.ERROR_BAD_VALUE
                            else {
                                applyShuffleMode(mode)
                                SessionResult.RESULT_SUCCESS
                            }
                        }
                        StreamingSessionCommands.SET_VIDEO_ENABLED.customAction -> {
                            if (!args.containsKey(StreamingSessionCommands.KEY_VIDEO_ENABLED)) SessionError.ERROR_BAD_VALUE
                            else {
                                applyVideoEnabled(args.getBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED))
                                SessionResult.RESULT_SUCCESS
                            }
                        }
                        StreamingSessionCommands.SET_QUALITY.customAction -> {
                            val quality = StreamingQuality.fromName(args.getString(StreamingSessionCommands.KEY_QUALITY))
                            if (quality == null) SessionError.ERROR_BAD_VALUE
                            else {
                                applyQuality(quality)
                                SessionResult.RESULT_SUCCESS
                            }
                        }
                        StreamingSessionCommands.SET_SLEEP_TIMER.customAction -> {
                            val minutes = args.getInt(StreamingSessionCommands.KEY_SLEEP_MINUTES, -1)
                            if (minutes !in 0..180) SessionError.ERROR_BAD_VALUE
                            else {
                                setSleepTimer(minutes)
                                SessionResult.RESULT_SUCCESS
                            }
                        }
                        StreamingSessionCommands.CLEAR_CACHE.customAction -> {
                            cancelPrewarm()
                            repository.clearCache()
                            val result = com.google.common.util.concurrent.SettableFuture.create<SessionResult>()
                            val job = serviceScope.launch {
                                val cleared = withContext(Dispatchers.IO) { mediaCache.clear() }
                                result.set(SessionResult(if (cleared) SessionResult.RESULT_SUCCESS else SessionError.ERROR_IO))
                            }
                            job.invokeOnCompletion { if (it != null) result.cancel(false) }
                            return result
                        }
                        StreamingSessionCommands.GET_DETAILS.customAction -> SessionResult.RESULT_SUCCESS
                        StreamingSessionCommands.RETRY_QUEUE_FEED.customAction -> {
                            if (queueFeedChanged) SessionError.ERROR_INVALID_STATE else {
                                // Invalidate the old fetch/backoff before retrying the same cursor.
                                cancelQueueFeedLoad()
                                queueFeedRetryAtMs = 0L
                                queueFeedFailed = false
                                publishDetails()
                                updateQueueFeed()
                                SessionResult.RESULT_SUCCESS
                            }
                        }
                        else -> SessionError.ERROR_NOT_SUPPORTED
                    }
                    return Futures.immediateFuture(SessionResult(result, details()))
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    if (mediaSession.player.mediaItemCount + mediaItems.size > MAX_QUEUE_ITEMS ||
                        !validItems(mediaItems, controller)) {
                        return Futures.immediateFailedFuture(
                            IllegalArgumentException("Invalid streaming queue")
                        )
                    }
                    restoreGate.queueChanged()
                    canPersistPlayback = true
                    if (controller.packageName == packageName) {
                        playNextRequests.addAll(mediaItems.filter {
                            it.requestMetadata.extras?.getBoolean(PLAY_NEXT_REQUEST) == true
                        }.map { it.mediaId })
                    }
                    val reservedIds = (0 until mediaSession.player.mediaItemCount).mapNotNull {
                        mediaSession.player.getMediaItemAt(it).mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID)
                    }.toSet()
                    val safe = sanitizeItems(mediaItems, controller.packageName == packageName, reservedIds)
                    if (controller.packageName == packageName) {
                        val selected = mediaItems.indexOfFirst {
                            it.requestMetadata.extras?.getBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED) == true
                        }
                        if (selected >= 0) {
                            requestedVideoEntry = safe[selected].queueEntryId()
                            setVideoSelection(true)
                        }
                    }
                    return Futures.immediateFuture(safe)
                }

                override fun onSetMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val feedBundle = mediaItems.firstOrNull()?.mediaMetadata?.extras
                        ?.getBundle(StreamingSessionCommands.KEY_QUEUE_FEED)
                    val feed = StreamingQueueFeed.fromBundle(feedBundle)
                    if (!validItems(mediaItems, controller) || (feedBundle != null &&
                            (controller.packageName != packageName || feed == null))) {
                        return Futures.immediateFailedFuture(
                            IllegalArgumentException("Invalid streaming queue")
                        )
                    }
                    restoreGate.queueChanged()
                    canPersistPlayback = true
                    newShuffleQueue = true
                    removedQueueEntries.clear()
                    shuffleSeed = System.nanoTime()
                    pendingShuffleOrder = null
                    pendingShuffleTracks = null
                    appliedShuffleTracks = emptyList()
                    shuffleWindowOrder = emptyList()
                    shuffleCurrentWindow = null
                    shuffleNextWindows = emptyList()
                    playNextRequests.clear()
                    autoplaySeeds.clear()
                    autoplayHistory.clear()
                    videoFailedTrackId = null
                    setQueueFeed(feed ?: mediaItems.lastOrNull()?.mediaId
                        ?.let(StreamingQueueFeed::autoplay), mediaItems.lastOrNull()?.mediaId)
                    val safe = sanitizeItems(mediaItems, controller.packageName == packageName)
                    if (controller.packageName == packageName) {
                        val intent = mediaItems.firstOrNull()?.requestMetadata?.extras
                        if (intent?.containsKey(StreamingSessionCommands.KEY_VIDEO_ENABLED) == true) {
                            setVideoSelection(intent.getBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED))
                        }
                    }
                    requestedVideoEntry = safe.getOrNull(startIndex.coerceAtLeast(0))?.queueEntryId()
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(safe, startIndex, startPositionMs))
                }

                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    heldPlayback?.let { held ->
                        heldPlayback = null
                        restoreGate.queueChanged()
                        canPersistPlayback = true
                        held.saved?.let { saved ->
                            mediaSession.player.repeatMode = saved.repeatMode
                            restoreShuffleState(saved)
                            setQueueFeed(saved.queueFeed, saved.tracks.lastOrNull()?.id)
                        }
                        return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                            held.items, held.index, held.positionMs))
                    }
                    val loaded = library.state.value
                    if (!loaded.isLoaded && !canPersistPlayback) {
                        // Media3 unconditionally applies/play-resumes the result, even after a
                        // failed asynchronous future. Never leave an old queue result pending.
                        restoreGate.resumeBeforeLoad()
                        return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                            emptyList(), C.INDEX_UNSET, C.TIME_UNSET))
                    }
                    val saved = snapshot() ?: loaded.playback
                    restoreGate.queueChanged()
                    canPersistPlayback = true
                    mediaSession.player.repeatMode = saved.repeatMode
                    restoreShuffleState(saved)
                    setQueueFeed(saved.queueFeed, saved.tracks.lastOrNull()?.id)
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                        saved.tracks.map { it.toMediaItem() }, saved.index, saved.positionMs))
                }

                private fun validItems(items: List<MediaItem>, controller: MediaSession.ControllerInfo) =
                    items.size <= MAX_QUEUE_ITEMS && items.all {
                        if (it.localConfiguration?.uri?.scheme == "content") {
                            controller.packageName == packageName &&
                                it.mediaId == it.localConfiguration?.uri.toString()
                        } else StreamingUrls.isVideoId(it.mediaId)
                    }

                // The session never accepts arbitrary playback URLs supplied by controllers.
                private fun sanitizeItems(items: List<MediaItem>, trusted: Boolean,
                                          reservedIds: Set<String> = emptySet()): MutableList<MediaItem> {
                    val entryIds = StreamingQueueEntryIds.assign(items.map { item ->
                        item.mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID).takeIf { trusted }
                    }, reservedIds)
                    return items.mapIndexed { index, item ->
                        if (item.localConfiguration?.uri?.scheme == "content") {
                            // Local items are accepted only from our own app. Keep the bounded
                            // original recording identity needed by downloaded-video hearts.
                            val extras = Bundle().apply {
                                putString(STREAMING_QUEUE_ENTRY_ID, entryIds[index])
                                item.mediaMetadata.extras?.getString(DOWNLOADED_VIDEO_SOURCE_ID)
                                    ?.takeIf(StreamingUrls::isVideoId)?.let {
                                        putString(DOWNLOADED_VIDEO_SOURCE_ID, it)
                                    }
                                item.mediaMetadata.extras?.getString(DOWNLOADED_VIDEO_SOURCE_ARTWORK)
                                    ?.takeIf(StreamingUrls::isHttps)?.let {
                                        putString(DOWNLOADED_VIDEO_SOURCE_ARTWORK, it)
                                    }
                            }
                            return@mapIndexed item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                                .setExtras(extras.takeUnless { it.isEmpty }).build())
                                .setRequestMetadata(MediaItem.RequestMetadata.EMPTY).build()
                        }
                        item.buildUpon()
                            .setRequestMetadata(MediaItem.RequestMetadata.EMPTY)
                            .setUri(StreamingUrls.watchUrl(item.mediaId))
                            .setMimeType(null)
                            .setMediaMetadata(item.mediaMetadata.buildUpon()
                                .setExtras(Bundle().apply {
                                    putString(STREAMING_ARTWORK_TRACK_ID, item.mediaId)
                                    putString(STREAMING_QUEUE_ENTRY_ID, entryIds[index])
                                })
                                .setArtworkUri(item.mediaMetadata.artworkUri
                                    ?.takeIf { StreamingUrls.isHttps(it.toString()) })
                                .build())
                            .build()
                    }.toMutableList()
                }
            })
            .build()
        activeService = this
        appliedQuality = settings.effectiveQuality()
        appliedQualitySelection = settings.quality.value
        appliedDataSaver = settings.dataSaver.value
        connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        connectivity?.registerDefaultNetworkCallback(networkCallback)
        ContextCompat.registerReceiver(this, restrictionReceiver,
            IntentFilter(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        serviceScope.launch {
            combine(settings.quality, settings.mobileQuality, settings.dataSaver) { _, _, _ -> Unit }
                .collect { refreshQualityPolicy() }
        }
        restoreQueue()
    }

    private fun restoreQueue() {
        val version = restoreGate.generation
        restoreJob = serviceScope.launch {
            try {
                val saved = library.load().playback
                val currentPlayer = player ?: return@launch
                canPersistPlayback = true
                if (!restoreGate.mayRestore(version, currentPlayer.mediaItemCount != 0)) {
                    return@launch
                }
                val resume = restoreGate.shouldPlayAfterRestore(version, currentPlayer.playWhenReady)
                restoreGate.restored()
                if (!resume && !settings.streamingPreferred.value && saved.tracks.isNotEmpty()) {
                    // Opening the app/controller while local music owns playback must not
                    // recreate a second paused card from the persisted streaming queue.
                    heldPlayback = StreamingPlaybackHandoff(saved.tracks.map { it.toMediaItem() },
                        saved.index, saved.positionMs, saved)
                    return@launch
                }
                restoreShuffleState(saved)
                setQueueFeed(saved.queueFeed, saved.tracks.lastOrNull()?.id)
                if (saved.tracks.isEmpty()) {
                    currentPlayer.pause()
                    return@launch
                }
                currentPlayer.setMediaItems(saved.tracks.map { it.toMediaItem() }, saved.index, saved.positionMs)
                currentPlayer.repeatMode = saved.repeatMode
                updateShuffleOrder()
                // App launch restores paused; an early explicit media-button resume may start.
                currentPlayer.playWhenReady = resume
                if (resume) currentPlayer.prepare()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // A damaged/unavailable private library must not prevent a fresh streaming session.
                player?.takeIf { restoreGate.mayRestore(version, it.mediaItemCount != 0) }?.let {
                    restoreGate.restored()
                    it.pause()
                }
            } finally {
                // A held or empty queue can finish loading without a timeline event.
                // Controllers must observe that distinction before choosing a new session.
                publishDetails()
            }
        }
    }

    private var snapshotTimeline: Timeline? = null
    private var persistedTracks = emptyList<StreamingTrack>()
    private var persistedShuffleOrder = emptyList<Int>()

    private fun snapshot(): StreamingPlaybackSnapshot? {
        heldPlayback?.let { return it.saved }
        if (!canPersistPlayback) return null
        val currentPlayer = player ?: return null
        // Local video content permissions belong to the device library, while this file
        // deliberately contains only stable YouTube metadata and never arbitrary URIs.
        if (snapshotTimeline !== currentPlayer.currentTimeline) {
            snapshotTimeline = currentPlayer.currentTimeline
            persistedTracks = queueTracks()
            persistedShuffleOrder = when {
                shuffleMode == StreamingShuffleMode.OFF -> emptyList()
                pendingShuffleTracks == persistedTracks -> pendingShuffleOrder.orEmpty()
                appliedShuffleTracks == persistedTracks -> nativeShuffleOrder()
                else -> emptyList()
            }
        }
        if (persistedTracks.size != currentPlayer.mediaItemCount) return null
        val tracks = persistedTracks
        return StreamingPlaybackSnapshot(
            tracks = tracks,
            index = currentPlayer.currentMediaItemIndex.coerceAtLeast(0),
            positionMs = currentPlayer.currentPosition.coerceAtLeast(0L),
            repeatMode = currentPlayer.repeatMode,
            shuffleEnabled = shuffleMode != StreamingShuffleMode.OFF,
            shuffleMode = shuffleMode,
            shuffleSeed = shuffleSeed,
            shuffleOrder = if (shuffleMode == StreamingShuffleMode.OFF) emptyList() else persistedShuffleOrder,
            queueFeed = queueFeed
        )
    }

    private fun persistPlayback() {
        persistJob?.cancel()
        persistJob = serviceScope.launch {
            delay(300L)
            val saved = snapshot() ?: return@launch
            try {
                library.savePlayback(saved)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
    }

    private fun recordCurrentTrack() {
        val currentPlayer = player ?: return
        if (!currentPlayer.isPlaying) return
        val track = currentPlayer.currentMediaItem?.toStreamingTrack() ?: return
        if (recordedTrackId == track.id) return
        recordedTrackId = track.id
        autoplayHistory.remove(track.id)
        autoplayHistory.add(track.id)
        while (autoplayHistory.size > AUTOPLAY_HISTORY_LIMIT) {
            autoplayHistory.remove(autoplayHistory.first())
        }
        serviceScope.launch {
            try {
                library.recordPlayback(track)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
    }

    private fun applyQuality(quality: StreamingQuality) {
        if (settings.quality.value == quality) return
        settings.setQuality(quality)
        refreshQualityPolicy()
    }

    private fun recoverNetworkPlayback(network: Network) {
        val manager = connectivity ?: return
        if (manager.activeNetwork != network ||
            manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) return
        val current = player ?: return
        // A disconnected loader has exhausted its bounded retries. A validated connection
        // retries the retained cursor, but an explicit pause must remain paused.
        if (current.playWhenReady && current.playerError?.isNetworkFailure() == true) current.prepare()
    }

    private fun refreshQualityPolicy(recoverBuffer: Boolean = false) {
        if (settings.quality.value != StreamingQuality.AUTO) adaptiveQualityCap = null
        val effective = capStreamingQuality(settings.effectiveQuality(),
            adaptiveQualityCap.takeIf { settings.quality.value == StreamingQuality.AUTO })
        sourceQuality = effective
        offline = connectivity?.activeNetwork == null
        metered = settings.isMetered()
        bufferProfile = streamingBufferProfile(metered, effective == StreamingQuality.DATA_SAVER, videoEnabled)
        unmeteredWifi = settings.onUnmeteredWifi()
        val selection = settings.quality.value
        val saver = settings.dataSaver.value
        val explicitChange = appliedQualitySelection != selection || appliedDataSaver != saver
        appliedQualitySelection = selection
        appliedDataSaver = saver
        val effectiveChanged = appliedQuality != effective
        if (effectiveChanged) {
            appliedQuality = effective
            cancelPrewarm()
            player?.setPreloadConfiguration(ExoPlayer.PreloadConfiguration.DEFAULT)
        }
        // Wi-Fi/cellular handoffs must not discard the currently playing buffer. AUTO
        // applies the new tier to future sources; explicit quality/saver changes apply now,
        // including when a handoff already changed the target but not the playing rendition.
        if ((explicitChange || recoverBuffer) && (effectiveChanged || resolvedAudio?.quality != effective) &&
            player?.currentMediaItem?.localConfiguration?.uri?.scheme != "content") {
            reopenPlaybackSources()
        }
        player?.let(::configureNativePreload)
        updatePrewarm()
        publishDetails()
    }

    private fun effectivePlaybackQuality(): StreamingQuality = sourceQuality

    private fun finishBuffer() {
        if (bufferStartedMs != 0L) StreamingTiming.event(activeEntry,
            "buffer cause=$bufferCause duration_ms=${SystemClock.elapsedRealtime() - bufferStartedMs}")
        bufferStartedMs = 0L
    }

    private fun watchRebuffer() {
        val current = player ?: return
        val id = current.currentMediaItem?.mediaId ?: return
        if (!current.playWhenReady || !hasPlayedCurrentTrack || !StreamingUrls.isVideoId(id) ||
            SystemClock.elapsedRealtime() < seekingUntilMs) return
        rebufferJob?.cancel()
        val entry = activeEntry
        val startedAt = SystemClock.elapsedRealtime()
        recentRebuffers.addLast(startedAt)
        while (recentRebuffers.isNotEmpty() && startedAt - recentRebuffers.first() > 60_000L) {
            recentRebuffers.removeFirst()
        }
        rebufferJob = serviceScope.launch {
            while (isActive && activeEntry == entry && current.playWhenReady &&
                current.playbackState == Player.STATE_BUFFERING) {
                delay(1_000L)
                val now = SystemClock.elapsedRealtime()
                if (now - lastAdaptiveChangeMs < 15_000L) continue
                val next = streamingRebufferQuality(settings.quality.value, effectivePlaybackQuality(),
                    hasPlayedCurrentTrack, now - startedAt, recentRebuffers.size) ?: continue
                adaptiveQualityCap = next
                lastAdaptiveChangeMs = now
                traceStreamingTiming("rebuffer_recovery elapsed_ms=${now - startedAt} quality=${next.name}")
                refreshQualityPolicy(recoverBuffer = true)
                break
            }
        }
    }

    private fun applyVideoEnabled(enabled: Boolean) {
        if (enabled) videoFailedTrackId = null
        if (videoEnabled == enabled) return
        if (enabled) StreamingTiming.begin(activeEntry, "video_tab")
        setVideoSelection(enabled)
        val current = player ?: return
        if (enabled && current.currentMediaItem?.localConfiguration?.uri?.scheme != "content" &&
            current.currentMediaItem?.queueEntryId() !in videoSourceEntries) reopenPlaybackSources()
        else publishDetails()
    }

    private fun setVideoSelection(enabled: Boolean) {
        videoEnabled = enabled
        val current = player ?: return
        bufferProfile = streamingBufferProfile(metered, sourceQuality == StreamingQuality.DATA_SAVER, enabled)
        current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled).build()
        configureNativePreload(current)
        if (enabled) cancelPrewarm()
    }

    /** Media3 can update equivalent URIs in place. Change the source token to request a fresh
     * progressive period and keep the other windows, their preload samples and the cursor. */
    private fun reopenPlaybackSources() {
        val current = player ?: return
        val item = current.currentMediaItem ?: return
        val index = current.currentMediaItemIndex
        val entry = item.queueEntryId()
        requestedVideoEntry = entry
        val position = current.currentPosition.coerceAtLeast(0L)
        val retry = current.playerError != null
        val order = if (shuffleMode != StreamingShuffleMode.OFF) nativeShuffleOrder() else emptyList()
        val oldWindow = current.currentTimeline.getWindow(index, Timeline.Window()).uid
        cancelPrewarm()
        seekingUntilMs = SystemClock.elapsedRealtime() + 5_000L
        rebufferJob?.cancel()
        resolutionGeneration++
        resolvedMetadata.remove(item.mediaId)
        resolvedAudio = null
        current.replaceMediaItem(index, item.buildUpon().setCustomCacheKey("source-$resolutionGeneration").build())
        current.seekTo(index, position)
        if (order.isNotEmpty()) {
            val fresh = current.currentTimeline.getWindow(index, Timeline.Window()).uid
            shuffleWindowOrder = shuffleWindowOrder.map { if (it == oldWindow) fresh else it }
            shuffleNextWindows = shuffleNextWindows.map { if (it == oldWindow) fresh else it }
            shuffleQueueWindows = queueWindowIds()
            shuffleCurrentWindow = fresh
            current.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), shuffleSeed))
        }
        if (retry) current.prepare()
        publishDetails()
    }

    private fun queueTracks(): List<StreamingTrack> {
        val currentPlayer = player ?: return emptyList()
        return (0 until currentPlayer.mediaItemCount).mapNotNull {
            currentPlayer.getMediaItemAt(it).toStreamingTrack()
        }
    }

    private fun MediaItem.queueEntryId(): String? = mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID)

    private fun queueEntryIds(): List<String> {
        val current = player ?: return emptyList()
        return (0 until current.mediaItemCount).mapNotNull { current.getMediaItemAt(it).queueEntryId() }
    }

    private fun effectiveQueueEntryIds(): List<String> {
        val current = player ?: return emptyList()
        return queuePlaybackOrder(current).mapNotNull { current.getMediaItemAt(it).queueEntryId() }
    }

    /** Apply a user's order without asking the shuffle planner to reshuffle unrelated entries. */
    private fun applyExplicitQueueOrder(entryIds: List<String>) {
        val current = player ?: return
        if (shuffleMode != StreamingShuffleMode.OFF) {
            val physical = queueEntryIds()
            val positions = physical.withIndex().associate { it.value to it.index }
            val indices = entryIds.map { positions[it] ?: return }
            if (!StreamingShufflePlanner.isPermutation(indices, physical.size)) return
            shuffleJob?.cancel()
            shuffleGeneration++
            val windows = queueWindowIds()
            val tracks = shuffleTracks()
            newShuffleQueue = false
            pendingShuffleTracks = null
            pendingShuffleOrder = null
            shuffleQueueTracks = tracks
            shuffleQueueWindows = windows
            appliedShuffleTracks = tracks
            shuffleWindowOrder = indices.map(windows::get)
            shuffleCurrentWindow = windows.getOrNull(current.currentMediaItemIndex)
            shuffleNextWindows = emptyList()
            current.setShuffleOrder(DefaultShuffleOrder(indices.toIntArray(), shuffleSeed))
        }
        publishDetails()
        persistPlayback()
        updatePrewarm()
    }

    private fun editQueue(command: SessionCommand, args: Bundle): SessionResult {
        val current = player ?: return SessionResult(SessionError.ERROR_INVALID_STATE)
        val physical = queueEntryIds()
        val order = effectiveQueueEntryIds()
        val entry = args.getString(StreamingSessionCommands.KEY_ENTRY_ID)
        val index = physical.indexOf(entry)
        if (command.customAction == StreamingSessionCommands.RESTORE_QUEUE_ENTRY.customAction) {
            val token = args.getString(StreamingSessionCommands.KEY_UNDO_TOKEN)
            val removed = removedQueueEntries[token] ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
            if (current.mediaItemCount >= MAX_QUEUE_ITEMS) return SessionResult(SessionError.ERROR_INVALID_STATE)
            val restoredId = removed.item.queueEntryId() ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
            if (restoredId in physical) return SessionResult(SessionError.ERROR_INVALID_STATE)
            val restoredPhysical = StreamingQueueOrder.restore(physical, removed.physicalOrder, restoredId)
            val restoredOrder = StreamingQueueOrder.restore(order, removed.playbackOrder, restoredId)
            current.addMediaItem(restoredPhysical.indexOf(restoredId), removed.item)
            removedQueueEntries.remove(token)
            applyExplicitQueueOrder(restoredOrder)
            return SessionResult(SessionResult.RESULT_SUCCESS, details())
        }
        if (entry == null || index < 0) return SessionResult(SessionError.ERROR_BAD_VALUE)
        when (command.customAction) {
            StreamingSessionCommands.PLAY_QUEUE_ENTRY.customAction -> {
                current.seekToDefaultPosition(index)
                current.prepare()
                current.play()
            }
            StreamingSessionCommands.MOVE_QUEUE_ENTRY.customAction -> {
                val target = args.getString(StreamingSessionCommands.KEY_TARGET_ENTRY_ID)
                    ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
                val displayed = if (current.repeatMode == Player.REPEAT_MODE_ALL) {
                    val sections = StreamingQueueOrder.sections(order, current.currentMediaItem?.queueEntryId(), true)
                    listOfNotNull(sections.now) + sections.next
                } else order
                val reordered = StreamingQueueOrder.move(displayed, entry, target)
                    ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
                if (shuffleMode == StreamingShuffleMode.OFF) {
                    // In repeat-all the visible future can wrap past physical index zero.
                    // Move occurrences without replacing sources, preserving the playing item.
                    val positions = physical.toMutableList()
                    reordered.forEachIndexed { destination, id ->
                        val source = positions.indexOf(id)
                        if (source != destination) {
                            current.moveMediaItem(source, destination)
                            positions.add(destination, positions.removeAt(source))
                        }
                    }
                }
                applyExplicitQueueOrder(reordered)
            }
            StreamingSessionCommands.REMOVE_QUEUE_ENTRY.customAction -> {
                val pending = current.currentMediaItem?.queueEntryId() != entry
                val token = java.util.UUID.randomUUID().toString()
                if (pending) {
                    removedQueueEntries[token] = RemovedQueueEntry(current.getMediaItemAt(index), physical, order)
                    while (removedQueueEntries.size > 8) removedQueueEntries.remove(removedQueueEntries.keys.first())
                }
                restoreGate.queueChanged()
                canPersistPlayback = true
                current.removeMediaItem(index)
                applyExplicitQueueOrder(order.filterNot { it == entry })
                return SessionResult(SessionResult.RESULT_SUCCESS, details().apply {
                    if (pending) putString(StreamingSessionCommands.KEY_UNDO_TOKEN, token)
                })
            }
        }
        return SessionResult(SessionResult.RESULT_SUCCESS, details())
    }

    private fun shuffleTracks(): List<StreamingTrack> {
        val currentPlayer = player ?: return emptyList()
        return (0 until currentPlayer.mediaItemCount).map { index ->
            val item = currentPlayer.getMediaItemAt(index)
            // Downloads still occupy a real queue slot even when no catalogue ID is known.
            item.toLibraryTrack() ?: StreamingTrack(item.mediaId,
                item.mediaMetadata.title?.toString().orEmpty(), item.mediaMetadata.artist?.toString().orEmpty(),
                item.mediaMetadata.durationMs ?: 0L, null)
        }
    }

    private fun nativeShuffleOrder(): List<Int> {
        val timeline = player?.currentTimeline ?: return emptyList()
        return StreamingQueueOrder.indices(timeline, true)
    }

    private fun queueWindowIds(): List<Any> {
        val timeline = player?.currentTimeline ?: return emptyList()
        val window = Timeline.Window()
        return (0 until timeline.windowCount).map { timeline.getWindow(it, window).uid }
    }

    private fun restoreShuffleState(saved: StreamingPlaybackSnapshot) {
        if (!shuffleWasChanged) {
            shuffleMode = saved.shuffleMode
            shuffleSeed = saved.shuffleSeed
            pendingShuffleOrder = saved.shuffleOrder
            pendingShuffleTracks = saved.tracks
        }
        newShuffleQueue = true
        appliedShuffleTracks = emptyList()
        shuffleWindowOrder = emptyList()
        shuffleCurrentWindow = null
        shuffleNextWindows = emptyList()
        playNextRequests.clear()
        player?.shuffleModeEnabled = shuffleMode != StreamingShuffleMode.OFF
        publishDetails()
    }

    private fun applyShuffleMode(mode: StreamingShuffleMode) {
        if (mode == shuffleMode) return
        val previous = player?.let { currentPlayer ->
            // OFF has no proven shuffled prefix: starting at a playlist's middle does not
            // mean earlier physical slots were heard. Active modes retain actual history.
            StreamingShufflePlanner.previousIndices(shuffleWindowOrder, shuffleCurrentWindow,
                queueWindowIds(), currentPlayer.currentMediaItemIndex)
        }.orEmpty()
        snapshotTimeline = null
        shuffleWasChanged = true
        shuffleMode = mode
        appliedShuffleTracks = emptyList()
        shuffleSeed = System.nanoTime()
        pendingShuffleOrder = null
        pendingShuffleTracks = null
        player?.shuffleModeEnabled = mode != StreamingShuffleMode.OFF
        updateShuffleOrder(force = true, previousIndicesOverride = previous)
        publishDetails()
        persistPlayback()
    }

    private fun updateShuffleOrder(force: Boolean = false, preservePrevious: Boolean = true,
                                   previousIndicesOverride: List<Int>? = null) {
        val currentPlayer = player ?: return
        val tracks = shuffleTracks()
        val windows = queueWindowIds()
        if (!force && !newShuffleQueue && tracks == shuffleQueueTracks && windows == shuffleQueueWindows) return
        val oldWindows = shuffleQueueWindows.toHashSet()
        shuffleQueueTracks = tracks
        shuffleQueueWindows = windows
        shuffleJob?.cancel()
        val generation = ++shuffleGeneration
        if (shuffleMode == StreamingShuffleMode.OFF || tracks.isEmpty()) {
            newShuffleQueue = false
            appliedShuffleTracks = emptyList()
            shuffleWindowOrder = emptyList()
            shuffleNextWindows = emptyList()
            playNextRequests.clear()
            return
        }
        val requestedMode = shuffleMode
        val seed = shuffleSeed
        val index = currentPlayer.currentMediaItemIndex.coerceIn(tracks.indices)
        val savedOrder = pendingShuffleOrder?.takeIf {
            pendingShuffleTracks == tracks && StreamingShufflePlanner.isPermutation(it, tracks.size)
        }
        if (savedOrder == null) {
            pendingShuffleOrder = null
            pendingShuffleTracks = null
        }
        val previous = previousIndicesOverride ?: if (preservePrevious && !newShuffleQueue) {
            // DefaultShuffleOrder may insert a brand-new item before the playing occurrence.
            // Only the prefix from the last planned timeline represents consumed history.
            StreamingShufflePlanner.previousIndices(shuffleWindowOrder, shuffleCurrentWindow, windows, index)
        } else emptyList()
        newShuffleQueue = false
        val insertedNext = windows.indices.filter {
            windows[it] !in oldWindows && playNextRequests.remove(tracks[it].id)
        }.map(windows::get)
        val consumedWindows = (previous + index).mapTo(HashSet(), windows::get)
        shuffleNextWindows = (insertedNext + shuffleNextWindows).distinct().filter {
            it in windows && it !in consumedWindows
        }
        if (insertedNext.isNotEmpty()) playNextRequests.clear()
        val positions = windows.withIndex().associate { it.value to it.index }
        val next = shuffleNextWindows.mapNotNull(positions::get)
        if (savedOrder == null) {
            // Until the worker finishes, only this prefix is proven history. Inventing an
            // interim future order would mark unheard tracks as consumed if playback advances.
            shuffleWindowOrder = (previous + index).map(windows::get)
        }
        val recent = autoplayRecentIds()
        shuffleJob = serviceScope.launch {
            val (indices, order) = withContext(Dispatchers.Default) {
                val context = currentCoroutineContext()
                val indices = savedOrder?.toIntArray() ?: StreamingShufflePlanner.order(
                    tracks, index, recent, requestedMode, seed, previous, next) { context.ensureActive() }
                indices to DefaultShuffleOrder(indices, seed)
            }
            if (generation != shuffleGeneration || requestedMode != shuffleMode ||
                tracks != shuffleTracks() || windows != queueWindowIds()) return@launch
            if (savedOrder == null && index != currentPlayer.currentMediaItemIndex) {
                updateShuffleOrder(force = true)
                return@launch
            }
            appliedShuffleTracks = tracks
            shuffleWindowOrder = indices.map(windows::get)
            shuffleCurrentWindow = windows.getOrNull(currentPlayer.currentMediaItemIndex)
            pendingShuffleOrder = null
            pendingShuffleTracks = null
            currentPlayer.setShuffleOrder(order)
            publishDetails()
            persistPlayback()
            updatePrewarm()
            updateQueueFeed()
        }
    }

    private fun cancelPrewarm() {
        prewarmJob?.cancel()
        prewarmJob = null
        prewarmKey = null
    }

    private fun setQueueFeed(feed: StreamingQueueFeed?, sourceTailId: String? = null) {
        cancelQueueFeedLoad()
        // Capture the source boundary once. Later queue edits must not change this anchor.
        queueFeed = feed?.let {
            if (it.source == StreamingQueueFeedSource.LOCAL && it.nextOffset != 0 && it.anchorTrackId == null) {
                it.copy(anchorTrackId = sourceTailId)
            } else it
        }?.validated() ?: sourceTailId?.let(StreamingQueueFeed::autoplay)
        queueFeedFailed = false
        queueFeedChanged = false
        queueFeedRetryAtMs = 0L
        publishDetails()
    }

    private fun cancelQueueFeedLoad() {
        queueFeedGeneration++
        queueFeedJob?.cancel()
        queueFeedJob = null
        queueFeedLoading = false
    }

    private fun queuePlaybackOrder(currentPlayer: ExoPlayer): List<Int> =
        if (shuffleMode == StreamingShuffleMode.OFF) (0 until currentPlayer.mediaItemCount).toList()
        else nativeShuffleOrder()

    /** Extend the metadata queue near its end, without resolving all of a playlist up front. */
    private fun updateQueueFeed() {
        val currentPlayer = player ?: return
        val feed = queueFeed ?: return
        if (queueFeedChanged) return
        // Repeat-all still loads missing playlist pages before wrapping. Radio alone
        // stops extending when the user explicitly chooses to repeat the existing queue.
        if (!streamingQueueFeedAllowed(feed.source, currentPlayer.repeatMode)) {
            if (queueFeedLoading) cancelQueueFeedLoad()
            return
        }
        if (!currentPlayer.playWhenReady || currentPlayer.playbackState == Player.STATE_IDLE) {
            if (queueFeedLoading) cancelQueueFeedLoad()
            return
        }
        // Stream extraction shares the player/decryption cache. Let startup fill its audio
        // buffer before optional radio discovery competes for the repository worker.
        if (feed.source == StreamingQueueFeedSource.AUTOPLAY && !currentPlayer.isPlaying &&
            currentPlayer.playbackState != Player.STATE_ENDED) return
        if (queueFeedLoading || SystemClock.elapsedRealtime() < queueFeedRetryAtMs ||
            currentPlayer.mediaItemCount == 0) return
        val currentIndex = currentPlayer.currentMediaItemIndex
        val order = queuePlaybackOrder(currentPlayer)
        val position = order.indexOf(currentIndex)
        val threshold = if (settings.effectiveQuality() == StreamingQuality.DATA_SAVER) 5 else QUEUE_FEED_THRESHOLD
        if (position < 0 || order.size - position - 1 > threshold) return
        val maximum = if (feed.source == StreamingQueueFeedSource.AUTOPLAY) AUTOPLAY_QUEUE_LIMIT else MAX_QUEUE_ITEMS
        // A full queue with no consumed history cannot accept a page. Leave its cursor
        // untouched until playback creates room instead of refetching it in a tight loop.
        if (!StreamingQueueFeedWindow.hasCapacity(order, currentIndex, maximum)) return
        val generation = queueFeedGeneration
        queueFeedLoading = true
        publishDetails()
        queueFeedJob = serviceScope.launch {
            try {
                val page = when (feed.source) {
                    StreamingQueueFeedSource.LOCAL -> {
                        val result = library.playlistTracksPageForPlayback(feed.playlistId,
                            requireNotNull(feed.nextOffset), feed.anchorTrackId, 100)
                        QueueFeedPage(result.tracks, result.nextOffset?.let { feed.copy(nextOffset = it) }, result.offset)
                    }
                    StreamingQueueFeedSource.ACCOUNT -> {
                        check(account.ensurePlaybackAccount(requireNotNull(feed.accountKey)))
                        check(account.selectedAccountKey == feed.accountKey)
                        val result = account.playlistTracksPage(feed.playlistId, feed.nextPageToken)
                        check(account.selectedAccountKey == feed.accountKey && feed.pageOffset <= result.tracks.size)
                        QueueFeedPage(result.tracks.drop(feed.pageOffset), result.nextPageToken?.let {
                            feed.copy(nextPageToken = it, pageOffset = 0)
                        })
                    }
                    StreamingQueueFeedSource.AUTOPLAY -> loadAutoplayPage(feed)
                }
                if (generation != queueFeedGeneration || queueFeed != feed || !currentPlayer.playWhenReady) return@launch
                if (page.accountKey != null && (page.accountKey != account.selectedAccountKey ||
                        !account.accountState.value.connected)) throw IOException("Mix account changed")
                val latestOrder = queuePlaybackOrder(currentPlayer)
                val selected = currentPlayer.currentMediaItemIndex
                val latestPosition = latestOrder.indexOf(selected)
                if (latestPosition < 0 || latestOrder.size - latestPosition - 1 > threshold) return@launch
                val safeTracks = page.tracks.mapNotNull(StreamingLibraryCodec::sanitizeTrack)
                val removals = StreamingQueueFeedWindow.removals(latestOrder, selected,
                    safeTracks.size, if (feed.source == StreamingQueueFeedSource.AUTOPLAY) AUTOPLAY_QUEUE_LIMIT
                        else MAX_QUEUE_ITEMS)
                val removed = removals.toHashSet()
                val history = latestOrder.take(latestPosition).filterNot(removed::contains).map { index ->
                    index - removals.count { it < index }
                }
                val capacity = (maximum - currentPlayer.mediaItemCount + removals.size).coerceAtLeast(0)
                val known = queueTracks().map { it.id }.toHashSet()
                val recent = autoplayRecentIds()
                val append = ArrayList<StreamingTrack>(capacity.coerceAtMost(safeTracks.size))
                var consumed = 0
                for (track in safeTracks) {
                    if (append.size == capacity) break
                    consumed++
                    // Playlist occurrences are intentional, including repeats across pages.
                    // Only generated radio candidates are deduplicated against the queue.
                    if (feed.source != StreamingQueueFeedSource.AUTOPLAY ||
                        (known.add(track.id) && (page.accountKey != null || track.id !in recent))) append.add(track)
                }
                val anchor = safeTracks.getOrNull(consumed - 1)?.id ?: feed.anchorTrackId
                queueFeed = if (consumed == safeTracks.size) page.next?.let {
                    if (it.source == StreamingQueueFeedSource.LOCAL) it.copy(anchorTrackId = anchor) else it
                } else when (feed.source) {
                    StreamingQueueFeedSource.LOCAL -> feed.copy(nextOffset = page.localOffset + consumed,
                        anchorTrackId = anchor)
                    StreamingQueueFeedSource.ACCOUNT -> feed.copy(pageOffset = feed.pageOffset + consumed)
                    // Related recommendations can be fetched again from a new seed. Unlike a
                    // playlist cursor they are never partially replayed from the same batch.
                    StreamingQueueFeedSource.AUTOPLAY -> page.next
                }
                if (queueFeed == null) queueFeed = currentPlayer.currentMediaItem?.mediaId
                    ?.let(StreamingQueueFeed::autoplay)
                if (append.isEmpty() && queueFeed == feed) {
                    throw IOException("Queue feed did not advance")
                }
                queueFeedFailed = false
                queueFeedRetryAtMs = 0L
                val wasEnded = currentPlayer.playbackState == Player.STATE_ENDED
                removeQueueFeedHistory(currentPlayer, removals)
                val previousCurrentIndex = currentPlayer.currentMediaItemIndex
                val firstAddedIndex = currentPlayer.mediaItemCount
                if (append.isNotEmpty()) currentPlayer.addMediaItems(append.map { it.toMediaItem() })
                if (wasEnded && append.isNotEmpty()) {
                    currentPlayer.seekTo(firstAddedIndex, 0L)
                    currentPlayer.prepare()
                }
                // Native insertion can put new shuffled items before the current occurrence.
                // Keep only the real consumed prefix as history when planning the extended queue.
                if (shuffleMode != StreamingShuffleMode.OFF) {
                    updateShuffleOrder(force = true, previousIndicesOverride =
                        if (wasEnded && append.isNotEmpty()) history + previousCurrentIndex else history)
                }
                persistPlayback()
                updatePrewarm()
                traceStreamingTiming("queue_feed appended=${append.size} queued=${currentPlayer.mediaItemCount}")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (generation == queueFeedGeneration) {
                    if (error is AutoplayDiscoveryException) {
                        queueFeed = error.nextFeed
                        persistPlayback()
                    }
                    queueFeedFailed = true
                    queueFeedChanged = error is StreamingPlaylistChangedException
                    queueFeedRetryAtMs = if (queueFeedChanged) Long.MAX_VALUE
                        else SystemClock.elapsedRealtime() + 20_000L
                    publishDetails()
                    traceStreamingTiming(if (queueFeedChanged) "queue_feed_changed" else "queue_feed_unavailable")
                    if (!queueFeedChanged) delay(20_000L)
                }
            } finally {
                if (generation == queueFeedGeneration) {
                    queueFeedLoading = false
                    queueFeedJob = null
                    publishDetails()
                    updateQueueFeed()
                }
            }
        }
    }

    /** Descending contiguous ranges avoid rebuilding the current source or touching future items. */
    private fun removeQueueFeedHistory(currentPlayer: ExoPlayer, removals: List<Int>) {
        if (removals.isEmpty()) return
        var high = removals.first() + 1
        var low = removals.first()
        for (index in removals.drop(1)) {
            if (index == low - 1) low = index else {
                currentPlayer.removeMediaItems(low, high)
                high = index + 1
                low = index
            }
        }
        currentPlayer.removeMediaItems(low, high)
    }

    private data class QueueFeedPage(val tracks: List<StreamingTrack>, val next: StreamingQueueFeed?,
                                      val localOffset: Int = 0, val accountKey: String? = null)

    private suspend fun loadAccountMix(initial: StreamingQueueFeed): QueueFeedPage {
        val key = account.selectedAccountKey ?: throw IOException("Mix account unavailable")
        // Cursors belong to an account and provider. A changed account starts its own mix.
        var cursor = if (initial.accountKey == key) YouTubeMixCursor.decode(initial.nextPageToken) else null
        repeat(AUTOPLAY_DISCOVERY_ATTEMPTS) {
            val page = withTimeoutOrNull(12_000L) { account.mix(initial.playlistId, cursor) }
                ?: throw IOException("Account mix unavailable")
            check(account.selectedAccountKey == key && account.accountState.value.connected)
            val excluded = queueTracks().mapTo(HashSet()) { it.id }.apply { addAll(autoplayHistory) }
            // Familiar songs and alternate versions can be intentional parts of a personal mix.
            val fresh = page.tracks.mapNotNull(StreamingLibraryCodec::sanitizeTrack)
                .filter { excluded.add(it.id) }
            val next = page.next?.takeUnless { it == cursor }
            if (fresh.isNotEmpty()) return QueueFeedPage(fresh,
                next?.let { initial.copy(nextPageToken = it.encode(), accountKey = key) }
                    ?: StreamingQueueFeed.autoplay(fresh.last().id), accountKey = key)
            cursor = next ?: throw IOException("Account mix did not advance")
        }
        throw IOException("Account mix contains no new queue entries")
    }

    private class AutoplayDiscoveryException(val nextFeed: StreamingQueueFeed) :
        IOException("No fresh radio recommendations available")

    private fun autoplayRecentIds(): Set<String> = autoplayHistory +
        library.state.value.recentlyPlayed.map { it.track.id }

    /** Traverse related-song seeds instead of recycling one recommendation batch forever. */
    private suspend fun loadAutoplayPage(initial: StreamingQueueFeed): QueueFeedPage {
        val expectedAccount = account.selectedAccountKey ?: account.accountState.value.accountKey ?: initial.accountKey
        try {
            if (expectedAccount != null && !account.accountState.value.connected) {
                account.ensurePlaybackAccount(expectedAccount)
            }
            if (account.accountState.value.connected) return loadAccountMix(initial)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            // Expired accounts, empty personal mixes and provider failures all fall back
            // to the public catalogue without replacing the user's existing queue.
        }
        var feed = if (initial.accountKey != null) initial.copy(nextPageToken = null, accountKey = null) else initial
        val queued = queueTracks()
        val queuedIds = queued.map { it.id }.toSet()
        val recent = autoplayRecentIds()
        val candidates = ArrayList<StreamingTrack>()
        var seedPool = (queued + library.state.value.recentlyPlayed.map { it.track })
            .distinctBy { it.id }.take(AUTOPLAY_HISTORY_LIMIT)
        repeat(AUTOPLAY_DISCOVERY_ATTEMPTS) {
            val batchSize = if (effectivePlaybackQuality() == StreamingQuality.DATA_SAVER) 12 else AUTOPLAY_BATCH_SIZE
            val result = try {
                repository.relatedTracksPage(feed.playlistId, feed.nextPageToken)
            } catch (error: IOException) {
                // A missing/expired related page must still try artist/title discovery and
                // other seeds. Previously one unavailable seed stopped continuous playback.
                StreamingSearchResultsPage(emptyList())
            }
            autoplaySeeds.add(feed.playlistId)
            while (autoplaySeeds.size > AUTOPLAY_HISTORY_LIMIT) autoplaySeeds.remove(autoplaySeeds.first())
            val safe = result.tracks.mapNotNull(StreamingLibraryCodec::sanitizeTrack)
            val fresh = StreamingAutoplayPlanner.discoverCandidates(safe,
                seedPool.firstOrNull { it.id == feed.playlistId }, queuedIds, recent, batchSize,
                queuedTracks = queued + library.state.value.recentlyPlayed.map { it.track },
                preserveProviderOrder = true) { query, cursor ->
                repository.searchMusicPage(query, cursor).let { page ->
                    page.copy(tracks = page.tracks.mapNotNull(StreamingLibraryCodec::sanitizeTrack))
                }
            }
            seedPool = (fresh + safe + seedPool).distinctBy { it.id }.take(AUTOPLAY_HISTORY_LIMIT)
            val next = result.nextPageToken?.takeUnless { it == feed.nextPageToken }
                ?.let { feed.copy(nextPageToken = it) }
                ?: fresh.lastOrNull()?.id?.let(StreamingQueueFeed::autoplay)
                ?: StreamingAutoplayPlanner.nextSeed(seedPool, autoplaySeeds, autoplayRandom)?.id
                    ?.let(StreamingQueueFeed::autoplay)
            if (fresh.isNotEmpty()) {
                candidates.addAll(fresh)
                return QueueFeedPage(candidates, next ?: StreamingQueueFeed.autoplay(fresh.last().id))
            }
            if (next == null || next == feed) {
                val retry = StreamingAutoplayPlanner.nextSeed(seedPool, emptySet(), autoplayRandom)?.id
                    ?.let(StreamingQueueFeed::autoplay) ?: feed
                throw AutoplayDiscoveryException(retry)
            }
            feed = next
        }
        // Do not immediately retry a saturated recommendation graph in a tight loop.
        throw AutoplayDiscoveryException(feed)
    }

    private fun configureNativePreload(currentPlayer: ExoPlayer) {
        // Keep a small next-song buffer in AUTO too. LoadControl defers speculation while
        // the current song is loading; saver mode disables it and a handoff clears the pool.
        // Keep the pool through a seek's transient BUFFERING state to reuse existing samples.
        val reserve = currentPlayer.bufferedPosition - currentPlayer.currentPosition
        val complete = currentPlayer.duration > 0 && currentPlayer.bufferedPosition >= currentPlayer.duration
        val enabled = currentPlayer.isPlaying && bufferProfile.forwardMs == 90_000 && !videoEnabled &&
            unmeteredWifi && (reserve >= 20_000 || complete)
        fullyBufferedForPreload = enabled && complete
        preloadAllowed = enabled
        val targetDurationUs = if (enabled) 1_000_000L else C.TIME_UNSET
        if (currentPlayer.preloadConfiguration.targetPreloadDurationUs == targetDurationUs) return
        currentPlayer.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(targetDurationUs))
        StreamingTiming.event(activeEntry, "native_preload enabled=$enabled target_ms=${if (enabled) targetDurationUs / 1000 else 0}")
    }

    private fun cancelUnusedPrewarm(currentId: String? = activeEntry) {
        // If the warmed item becomes current before resolution completes, let its loader share
        // the in-flight result. Interrupt only work for an unrelated item after a skip.
        if (currentId == null || prewarmKey?.entry != currentId ||
            prewarmKey?.quality != effectivePlaybackQuality()) cancelPrewarm()
    }

    /** Resolve just the next item while audio is already playing, honoring shuffle/repeat. */
    private fun updatePrewarm() {
        val currentPlayer = player ?: return
        val nextIndex = currentPlayer.nextMediaItemIndex
        if (!currentPlayer.isPlaying) {
            if (currentPlayer.playWhenReady) cancelUnusedPrewarm() else cancelPrewarm()
            return
        }
        if (prewarmKey?.entry == activeEntry && prewarmJob?.isActive == true) return
        if (!preloadAllowed) {
            cancelPrewarm()
            return
        }
        if (nextIndex == C.INDEX_UNSET) {
            cancelPrewarm()
            return
        }
        val nextId = currentPlayer.getMediaItemAt(nextIndex).mediaId
        val entry = currentPlayer.getMediaItemAt(nextIndex).queueEntryId()
        if (!StreamingUrls.isVideoId(nextId) || entry == null || entry == activeEntry) {
            cancelPrewarm()
            return
        }
        val key = Prewarm(entry, nextId, effectivePlaybackQuality())
        if (key == prewarmKey) return
        cancelPrewarm()
        prewarmKey = key
        prewarmJob = serviceScope.launch {
            // Let the current loader fill its startup buffer before optional catalogue work.
            delay(500L)
            try {
                val startedAt = SystemClock.elapsedRealtime()
                runInterruptible(Dispatchers.IO) {
                    if (mediaCache.lookup(key.id, "audio", key.quality, 0L) == null)
                        StreamingTiming.forEntry(entry) { repository.prewarmAudio(key.id, key.quality) }
                }
                traceStreamingTiming("prewarm_ready resolve_ms=${SystemClock.elapsedRealtime() - startedAt}")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // A speculative failure must never affect current playback or suppress a real retry.
                traceStreamingTiming("prewarm_unavailable")
            }
        }
    }

    private fun setSleepTimer(minutes: Int) {
        mainHandler.removeCallbacks(sleepTimer)
        sleepAtMs = if (minutes == 0) 0L else System.currentTimeMillis() + minutes * 60_000L
        if (minutes > 0) mainHandler.postDelayed(sleepTimer, minutes * 60_000L)
        publishDetails()
    }

    private fun details(): Bundle = Bundle().apply {
        putString(StreamingSessionCommands.KEY_QUALITY, settings.quality.value.name)
        putString(StreamingSessionCommands.KEY_EFFECTIVE_QUALITY,
            (resolvedAudio?.quality ?: effectivePlaybackQuality()).name)
        putInt(StreamingSessionCommands.KEY_BITRATE_KBPS, resolvedAudio?.bitrateKbps ?: 0)
        putString(StreamingSessionCommands.KEY_MIME_TYPE, resolvedAudio?.mimeType)
        putString(StreamingSessionCommands.KEY_CODEC, resolvedAudio?.codec)
        putInt(StreamingSessionCommands.KEY_AUDIO_SESSION_ID, effectsSessionId)
        putLong(StreamingSessionCommands.KEY_SLEEP_AT, sleepAtMs)
        putString(StreamingSessionCommands.KEY_SHUFFLE_MODE, shuffleMode.name)
        putStringArrayList(StreamingSessionCommands.KEY_QUEUE_ORDER, ArrayList(effectiveQueueEntryIds()))
        putBoolean(StreamingSessionCommands.KEY_QUEUE_READY, canPersistPlayback)
        putBoolean(StreamingSessionCommands.KEY_QUEUE_HELD, heldPlayback != null)
        putBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_LOADING, queueFeedLoading && !queueFeedFailed)
        putBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_FAILED, queueFeedFailed)
        putBoolean(StreamingSessionCommands.KEY_QUEUE_FEED_CHANGED, queueFeedChanged)
        putBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED, videoEnabled)
        putBoolean(StreamingSessionCommands.KEY_VIDEO_FAILED,
            videoFailedTrackId != null && videoFailedTrackId == player?.currentMediaItem?.mediaId)
    }

    private fun publishDetails() {
        mediaSession?.setSessionExtras(details())
    }

    private fun closeEffectsSession() {
        if (effectsSessionId == C.AUDIO_SESSION_ID_UNSET) return
        sendBroadcast(Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, effectsSessionId)
            .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName))
        effectsSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    private fun relinquishMediaSession() {
        val current = player ?: return
        if (!canPersistPlayback && current.mediaItemCount == 0) {
            // A source switch while disk is loading is not an explicit queue clear.
            // Let restoreQueue retain the saved session as held playback when it arrives.
            restoreGate.paused()
            cancelQueueFeedLoad()
            cancelPrewarm()
            StreamingPlaybackHandoff.withdraw(current)
            return
        }
        if (heldPlayback == null) heldPlayback = StreamingPlaybackHandoff.capture(current, snapshot())
        // Invalidate a restore or queue-feed request that was started before local playback.
        restoreGate.queueChanged()
        cancelQueueFeedLoad()
        cancelPrewarm()
        StreamingPlaybackHandoff.withdraw(current)
        persistPlayback()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!isPlaybackOngoing) stopSelf()
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        resolutionGeneration++
        val saved = snapshot()
        restoreJob?.cancel()
        persistJob?.cancel()
        periodicSaveJob?.cancel()
        rebufferJob?.cancel()
        shuffleJob?.cancel()
        cancelQueueFeedLoad()
        cancelPrewarm()
        mainHandler.removeCallbacksAndMessages(null)
        connectivity?.unregisterNetworkCallback(networkCallback)
        connectivity = null
        unregisterReceiver(restrictionReceiver)
        closeEffectsSession()
        mediaSession?.release()
        mediaSession = null
        sessionArtwork?.close()
        sessionArtwork = null
        player?.release()
        player = null
        serviceScope.launch {
            try {
                if (saved != null) library.savePlayback(saved)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            } finally {
                serviceScope.cancel()
            }
        }
        super.onDestroy()
    }

    companion object {
        const val PLAY_NEXT_REQUEST = "retro.streaming.PLAY_NEXT"
        const val OPEN_STREAMING = "open_streaming"
        const val OPEN_STREAMING_PLAYER = "open_streaming_player"
        private const val MAX_QUEUE_ITEMS = StreamingLibraryLimits.QUEUE
        private const val QUEUE_FEED_THRESHOLD = 20
        private const val AUTOPLAY_QUEUE_LIMIT = 120
        private const val AUTOPLAY_BATCH_SIZE = 30
        private const val AUTOPLAY_HISTORY_LIMIT = 500
        private const val AUTOPLAY_DISCOVERY_ATTEMPTS = 5
        @Volatile private var activeService: StreamingPlaybackService? = null

        /** Called by the local playback path, including Cast and media-button requests. */
        @JvmStatic
        fun pauseForLocalPlayback(context: Context) {
            (context.applicationContext as Application).getKoin().get<StreamingSettings>()
                .setStreamingPreferred(false)
            val service = activeService ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.relinquishMediaSession()
            } else {
                Handler(Looper.getMainLooper()).post { service.relinquishMediaSession() }
            }
        }
    }
}

private fun PlaybackException.isNetworkFailure(): Boolean = errorCode in listOf(
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
) || isStreamingNetworkFailure(this)

/** Debug timing only: never log search text, track IDs, account data or signed media URLs. */
private fun traceStreamingTiming(message: String) {
    if (BuildConfig.DEBUG) Log.d("RetroStreamingTiming", message)
}
