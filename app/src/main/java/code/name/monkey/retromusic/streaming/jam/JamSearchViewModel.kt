package code.name.monkey.retromusic.streaming.jam

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import code.name.monkey.retromusic.streaming.StreamingRepository
import code.name.monkey.retromusic.streaming.StreamingSearchQuery
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class JamSearchState(val query: String = "", val tracks: List<StreamingTrack> = emptyList(),
                          val loading: Boolean = false, val failed: Boolean = false, val next: String? = null)

/** Jam browsing never starts local playback or overwrites the main RetroYT search. */
class JamSearchViewModel(private val catalogue: StreamingRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(JamSearchState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var generation = 0L
    private var failedToken: String? = null

    fun search(query: String, immediate: Boolean = false) {
        val normalized = StreamingSearchQuery.normalize(query)
        if (!immediate && normalized == state.value.query) return
        job?.cancel()
        failedToken = null
        val epoch = ++generation
        mutableState.value = JamSearchState(query = normalized, loading = normalized.isNotEmpty())
        if (normalized.isEmpty()) return
        job = viewModelScope.launch {
            if (!immediate) delay(350)
            load(epoch, null)
        }
    }

    fun more() {
        val previous = state.value
        if (previous.loading || previous.next == null) return
        mutableState.value = previous.copy(loading = true, failed = false)
        job = viewModelScope.launch { load(generation, previous.next) }
    }

    fun retry() {
        val previous = state.value
        if (previous.loading || !previous.failed) return
        mutableState.value = previous.copy(loading = true, failed = false)
        job = viewModelScope.launch { load(generation, failedToken) }
    }

    fun stop() { job?.cancel(); generation++; mutableState.value = state.value.copy(loading = false) }

    private suspend fun load(epoch: Long, token: String?) {
        val previous = state.value
        mutableState.value = previous.copy(loading = true, failed = false)
        try {
            val page = withContext(Dispatchers.IO) { catalogue.searchPage(previous.query, token) }
            val tracks = withContext(Dispatchers.Default) {
                (if (token == null) page.tracks else previous.tracks + page.tracks).distinctBy { it.id }.take(200)
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (epoch == generation) {
                failedToken = null
                mutableState.value = previous.copy(tracks = tracks, loading = false,
                    failed = false, next = page.nextPageToken.takeIf { it != token && tracks.size < 200 })
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (epoch == generation) {
                failedToken = token
                mutableState.value = previous.copy(loading = false, failed = true)
            }
        }
    }
}
