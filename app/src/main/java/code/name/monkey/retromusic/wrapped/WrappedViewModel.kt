package code.name.monkey.retromusic.wrapped

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate

internal enum class Chapter { INTRO, TOTAL, ARTIST, CALENDAR, SONG, TRACKS, ARTISTS, POSTER }

internal fun Wrapped.chapters() = Chapter.entries.filter {
    when (it) {
        Chapter.ARTIST -> artists > 0
        Chapter.ARTISTS -> artists > 1
        Chapter.TRACKS -> tracks > 1
        else -> true
    }
}

internal sealed interface StoryState {
    data object Loading : StoryState
    data object Empty : StoryState
    data object Failed : StoryState
    data class Ready(val wrapped: Wrapped) : StoryState
}

internal class WrappedViewModel(private val repository: WrappedRepository) : ViewModel() {
    private val mutableState = MutableStateFlow<StoryState>(StoryState.Loading)
    val state = mutableState.asStateFlow()
    private var started = false
    var index = 0
    var fraction = 0f
    var paused = false

    fun load(player: PlayerHistory) {
        if (started) return
        started = true
        mutableState.value = StoryState.Loading
        viewModelScope.launch {
            try {
                val story = repository.load(player, LocalDate.now())
                mutableState.value = if (story == null) StoryState.Empty else StoryState.Ready(story)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                started = false
                mutableState.value = StoryState.Failed
            }
        }
    }
}
