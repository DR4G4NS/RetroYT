package code.name.monkey.retromusic.extensions

import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.AudioMetadataReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Decode metadata off the UI thread and discard a result if this view now represents another song. */
fun Fragment.renderSongInfo(target: TextView, song: Song) {
    val request = Any()
    target.setTag(R.id.proposal_song_info_request, request)
    target.text = "—"
    viewLifecycleOwner.lifecycleScope.launch {
        val info = withContext(Dispatchers.IO) { AudioMetadataReader.read(song).quality.summary() }
        if (target.getTag(R.id.proposal_song_info_request) === request) target.text = info
    }
}
