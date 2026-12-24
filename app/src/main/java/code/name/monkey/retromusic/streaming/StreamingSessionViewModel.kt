package code.name.monkey.retromusic.streaming

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.SurfaceView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.media3.session.SessionCommand
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import code.name.monkey.retromusic.streaming.jam.JamRepository
import code.name.monkey.retromusic.streaming.jam.JamRole

/** One controller per activity, retained across rotation and shared by both player surfaces. */
class StreamingSessionViewModel(context: Context, val jam: JamRepository) : ViewModel() {
    private val appContext = context.applicationContext
    private val mutableController = MutableStateFlow<MediaController?>(null)
    val controller = mutableController.asStateFlow()
    private val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()
    private val mutableConnectionError = MutableStateFlow(false)
    val connectionError = mutableConnectionError.asStateFlow()
    private val mutableShuffleMode = MutableStateFlow(StreamingShuffleMode.OFF)
    val shuffleMode = mutableShuffleMode.asStateFlow()
    private val mutableVideoEnabled = MutableStateFlow(false)
    val videoEnabled = mutableVideoEnabled.asStateFlow()
    private var requestedShuffleMode: StreamingShuffleMode? = null
    private var shuffleRequestGeneration = 0L
    private var future: ListenableFuture<MediaController>? = null
    private var cleared = false
    // UI actions are short lived and bounded while the service starts.
    private val pending = ArrayDeque<(MediaController) -> Unit>()
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { changed() }
    }

    fun connect() {
        if (cleared || future != null || mutableController.value != null) return
        mutableConnectionError.value = false
        val connecting = MediaController.Builder(appContext,
            SessionToken(appContext, ComponentName(appContext, StreamingPlaybackService::class.java)))
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) { changed() }
                override fun onDisconnected(controller: MediaController) {
                    if (mutableController.value !== controller) return
                    controller.removeListener(listener)
                    mutableController.value = null
                    future?.let(MediaController::releaseFuture)
                    future = null
                    pending.clear()
                    requestedShuffleMode = null
                    shuffleRequestGeneration++
                    mutableConnectionError.value = true
                    changed()
                }
            }).buildAsync()
        future = connecting
        connecting.addListener({
            if (!cleared && future === connecting) {
                try {
                    val ready = connecting.get()
                    ready.addListener(listener)
                    mutableController.value = ready
                    changed()
                    while (pending.isNotEmpty()) pending.removeFirst()(ready)
                } catch (_: Exception) {
                    mutableController.value?.removeListener(listener)
                    mutableController.value = null
                    changed()
                    pending.clear()
                    requestedShuffleMode = null
                    shuffleRequestGeneration++
                    mutableConnectionError.value = true
                    future = null
                    MediaController.releaseFuture(connecting)
                }
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    fun withController(action: (MediaController) -> Unit) {
        if (cleared) return
        mutableController.value?.let { action(it); return }
        if (pending.size >= 16) pending.removeFirst()
        pending.addLast(action)
        connect()
    }

    fun setShuffleMode(mode: StreamingShuffleMode) {
        requestedShuffleMode = mode
        val generation = ++shuffleRequestGeneration
        mutableShuffleMode.value = mode
        withController { current ->
            val args = Bundle().apply { putString(StreamingSessionCommands.KEY_SHUFFLE_MODE, mode.name) }
            val result = current.sendCustomCommand(StreamingSessionCommands.SET_SHUFFLE_MODE, args)
            result.addListener({
                if (cleared || generation != shuffleRequestGeneration) return@addListener
                requestedShuffleMode = null
                val confirmed = try {
                    result.get().takeIf { it.resultCode == SessionResult.RESULT_SUCCESS }
                        ?.extras?.getString(StreamingSessionCommands.KEY_SHUFFLE_MODE)
                        ?.let { StreamingShuffleMode.fromName(it) }
                } catch (_: Exception) { null }
                if (confirmed != null) {
                    mutableShuffleMode.value = confirmed
                    mutableRevision.value += 1
                } else changed()
            }, ContextCompat.getMainExecutor(appContext))
        }
    }

    fun cycleShuffleMode() = setShuffleMode(mutableShuffleMode.value.next())

    fun setVideoEnabled(enabled: Boolean) {
        withController { current ->
            current.sendCustomCommand(StreamingSessionCommands.SET_VIDEO_ENABLED, Bundle().apply {
                putBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED, enabled)
            })
        }
    }

    fun attachVideoSurface(surface: SurfaceView) {
        withController { current ->
            if (current.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) current.setVideoSurfaceView(surface)
        }
    }

    fun detachVideoSurface(surface: SurfaceView) {
        mutableController.value?.let { current ->
            if (current.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) current.clearVideoSurfaceView(surface)
        }
    }

    fun playLocalVideo(uri: Uri, title: String, artist: String, durationMs: Long,
                       thumbnailUri: Uri? = null, sourceVideoId: String? = null, sourceThumbnailUrl: String? = null) {
        if (uri.scheme != "content") return
        val item = MediaItem.Builder().setMediaId(uri.toString()).setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title.take(512))
                .setArtist(artist.take(256)).setDurationMs(durationMs.takeIf { it > 0 })
                .setArtworkUri(thumbnailUri).setIsPlayable(true)
                .setExtras(Bundle().apply {
                    sourceVideoId?.takeIf(StreamingUrls::isVideoId)?.let { putString(DOWNLOADED_VIDEO_SOURCE_ID, it) }
                    sourceThumbnailUrl?.takeIf(StreamingUrls::isHttps)?.let { putString(DOWNLOADED_VIDEO_SOURCE_ARTWORK, it) }
                })
                .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO).build()).build()
        setShuffleMode(StreamingShuffleMode.OFF)
        withController { current ->
            current.repeatMode = Player.REPEAT_MODE_OFF
            current.setMediaItem(item.buildUpon().setRequestMetadata(MediaItem.RequestMetadata.Builder()
                .setExtras(Bundle().apply { putBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED, true) })
                .build()).build())
            current.prepare()
            current.play()
        }
    }

    fun resumePlayback() {
        if (jam.state.value.role == JamRole.GUEST) {
            if (!jam.state.value.playing) jam.playPause()
            return
        }
        withController { current ->
            if (current.mediaItemCount > 0 && current.playbackState == Player.STATE_IDLE) current.prepare()
            if (current.playbackState == Player.STATE_ENDED) current.seekToDefaultPosition()
            // An empty controller asks the service for resumption; its restore gate owns the
            // saved queue, cursor and shuffle order even while the library is still loading.
            current.play()
        }
    }

    fun playQueueWithFeed(tracks: List<StreamingTrack>, index: Int, feed: StreamingQueueFeed?, video: Boolean = false) {
        if (jam.state.value.role == JamRole.GUEST) {
            tracks.getOrNull(index)?.let(jam::add)
            return
        }
        if (index !in tracks.indices || tracks.size > StreamingLibraryLimits.QUEUE ||
            (feed != null && feed.validated() == null)) return
        val started = android.os.SystemClock.elapsedRealtime()
        val items = tracks.mapIndexed { position, track ->
            val item = track.toMediaItem()
            if (position != 0) item else item.buildUpon()
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setExtras(Bundle().apply {
                    putBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED, video)
                }).build())
                .setMediaMetadata(item.mediaMetadata.buildUpon()
                    .setExtras(Bundle(item.mediaMetadata.extras).apply {
                        if (feed != null) putBundle(StreamingSessionCommands.KEY_QUEUE_FEED, feed.toBundle())
                    }).build()).build()
        }
        val entry = items[index].mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID)
        StreamingTiming.begin(entry, "tap", started)
        withController { current ->
            StreamingTiming.event(entry, "session_wait_ms=${android.os.SystemClock.elapsedRealtime() - started}")
            // A newly selected song starts a fresh radio session, even if an earlier queue
            // had repeat-all enabled. Explicit repeat remains available during playback.
            current.repeatMode = Player.REPEAT_MODE_OFF
            current.setMediaItems(items, index, 0L)
            current.prepare()
            current.play()
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        withController { current ->
            if (fromIndex in 0 until current.mediaItemCount && toIndex in 0 until current.mediaItemCount) {
                current.moveMediaItem(fromIndex, toIndex)
            }
        }
    }

    fun removeQueueItem(index: Int) {
        withController { current ->
            if (index in 0 until current.mediaItemCount) current.removeMediaItem(index)
        }
    }

    internal fun editQueue(command: SessionCommand, entryId: String? = null,
                           targetEntryId: String? = null, undoToken: String? = null,
                           onResult: (SessionResult?) -> Unit = {}) {
        withController { current ->
            val result = current.sendCustomCommand(command, Bundle().apply {
                putString(StreamingSessionCommands.KEY_ENTRY_ID, entryId)
                putString(StreamingSessionCommands.KEY_TARGET_ENTRY_ID, targetEntryId)
                putString(StreamingSessionCommands.KEY_UNDO_TOKEN, undoToken)
            })
            result.addListener({
                if (!cleared) {
                    val value = try { result.get() } catch (_: Exception) { null }
                    changed()
                    onResult(value)
                }
            }, ContextCompat.getMainExecutor(appContext))
        }
    }

    private fun changed() {
        mutableController.value?.let { current ->
            mutableShuffleMode.value = requestedShuffleMode ?: StreamingShuffleMode.fromName(
                current.sessionExtras.getString(StreamingSessionCommands.KEY_SHUFFLE_MODE))
                ?: if (current.shuffleModeEnabled) StreamingShuffleMode.RANDOM else StreamingShuffleMode.OFF
            mutableVideoEnabled.value = current.sessionExtras.getBoolean(StreamingSessionCommands.KEY_VIDEO_ENABLED)
        }
        mutableRevision.value += 1
    }

    override fun onCleared() {
        cleared = true
        pending.clear()
        mutableController.value?.removeListener(listener)
        mutableController.value = null
        future?.let(MediaController::releaseFuture)
        future = null
        super.onCleared()
    }
}
