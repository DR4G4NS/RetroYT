package code.name.monkey.retromusic.streaming.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class StreamingLyricsPhase { IDLE, LOADING, SYNCED, PLAIN, INSTRUMENTAL, UNAVAILABLE, ERROR }

data class StreamingLyricsState(
    val trackId: String? = null,
    val phase: StreamingLyricsPhase = StreamingLyricsPhase.IDLE,
    val lyrics: StreamingLyricsResult? = null,
    val failure: StreamingLyricsFailure? = null
)

class StreamingLyricsViewModel(
    private val repository: StreamingLyricsRepository,
    private val localRepository: StreamingLocalLyricsRepository? = null
) : ViewModel() {
    private val mutableState = MutableStateFlow(StreamingLyricsState())
    val state = mutableState.asStateFlow()
    private var currentTrack: StreamingTrack? = null
    private var currentLocal: Pair<String, Long>? = null
    private var request: Job? = null
    private var generation = 0L

    fun load(track: StreamingTrack?, force: Boolean = false) {
        if (track == null) { clear(); return }
        if (!force && track.id == currentTrack?.id && track.durationMs == currentTrack?.durationMs &&
            track.title == currentTrack?.title && track.artist == currentTrack?.artist) return
        currentTrack = track
        currentLocal = null
        loadRequest(track.id) { repository.lyrics(track, force) }
    }

    fun loadLocal(mediaUri: String, durationMs: Long, force: Boolean = false) {
        val identity = mediaUri to durationMs.coerceAtLeast(0)
        if (!force && currentLocal == identity) return
        currentTrack = null
        currentLocal = identity
        loadRequest(mediaUri) {
            localRepository?.lyrics(mediaUri, identity.second, force)
                ?: StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)
        }
    }

    private fun loadRequest(trackId: String, load: suspend () -> StreamingLyricsResult) {
        request?.cancel()
        val sequence = ++generation
        mutableState.value = StreamingLyricsState(trackId, StreamingLyricsPhase.LOADING)
        request = viewModelScope.launch {
            try {
                val lyrics = load()
                ensureActive()
                if (sequence != generation) return@launch
                val phase = when (lyrics.kind) {
                    StreamingLyricsKind.SYNCED -> StreamingLyricsPhase.SYNCED
                    StreamingLyricsKind.PLAIN -> StreamingLyricsPhase.PLAIN
                    StreamingLyricsKind.INSTRUMENTAL -> StreamingLyricsPhase.INSTRUMENTAL
                    StreamingLyricsKind.UNAVAILABLE -> StreamingLyricsPhase.UNAVAILABLE
                }
                mutableState.value = StreamingLyricsState(trackId, phase, lyrics)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (sequence != generation) return@launch
                mutableState.value = StreamingLyricsState(trackId, StreamingLyricsPhase.ERROR,
                    failure = (failure as? StreamingLyricsException)?.failure ?: StreamingLyricsFailure.SERVICE)
            }
        }
    }

    fun retry() {
        currentTrack?.let { load(it, force = true); return }
        currentLocal?.let { loadLocal(it.first, it.second, force = true) }
    }

    fun clear() {
        generation++
        request?.cancel()
        request = null
        currentTrack = null
        currentLocal = null
        mutableState.value = StreamingLyricsState()
    }
}
