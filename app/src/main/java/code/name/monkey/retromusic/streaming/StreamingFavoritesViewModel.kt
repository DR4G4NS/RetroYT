package code.name.monkey.retromusic.streaming

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/** A heart tap belongs to the activity, even if its player sheet closes during the disk write. */
class StreamingFavoritesViewModel(private val library: StreamingLibraryRepository) : ViewModel() {
    fun toggle(track: StreamingTrack): Deferred<Unit> = viewModelScope.async {
        library.toggleFavorite(track, syncImmediately = false)
        Unit
    }
}
