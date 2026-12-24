package code.name.monkey.retromusic.fragments.streaming

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.ItemStreamingTrackBinding
import code.name.monkey.retromusic.extensions.accentOutlineColor
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import code.name.monkey.retromusic.glide.streaming.loadStreamingArtwork
import code.name.monkey.retromusic.util.StreamingTypography
import com.bumptech.glide.Glide

class StreamingTrackAdapter(
    private val onPlay: (List<StreamingTrack>, Int) -> Unit,
    private val onMore: (StreamingTrack) -> Unit
) : ListAdapter<StreamingTrack, StreamingTrackAdapter.TrackHolder>(TrackDiff) {
    private var playingId: String? = null

    fun setPlayback(currentId: String?, isPlaying: Boolean) {
        val nextId = currentId.takeIf { isPlaying }
        if (playingId == nextId) return
        val previousId = playingId
        playingId = nextId
        currentList.forEachIndexed { index, track ->
            if (track.id == previousId || track.id == nextId) notifyItemChanged(index, PLAYBACK_CHANGED)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TrackHolder =
        TrackHolder(ItemStreamingTrackBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: TrackHolder, position: Int) = holder.bind(getItem(position))

    override fun onBindViewHolder(holder: TrackHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PLAYBACK_CHANGED }) {
            holder.bindPlayback(getItem(position))
        } else {
            holder.bind(getItem(position))
        }
    }

    override fun onViewRecycled(holder: TrackHolder) {
        holder.clearArtwork()
        super.onViewRecycled(holder)
    }

    inner class TrackHolder(val binding: ItemStreamingTrackBinding) : RecyclerView.ViewHolder(binding.root) {
        // Recycling can run after Activity.onDestroy during a font/locale configuration change.
        // Reuse the live manager captured at creation; looking it up while clearing would assert.
        private val artworkRequests = Glide.with(binding.root)

        fun clearArtwork() = artworkRequests.clear(binding.artwork)

        init {
            StreamingTypography.configureCard(binding.title, binding.subtitle)
            binding.addToQueue.accentOutlineColor()
            binding.root.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onPlay(currentList.toList(), position)
            }
            binding.addToQueue.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onMore(getItem(position))
            }
            binding.root.setOnLongClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onMore(getItem(position))
                position != RecyclerView.NO_POSITION
            }
            ViewCompat.replaceAccessibilityAction(
                binding.root,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
                binding.root.context.getString(R.string.streaming_track_actions)
            ) { _, _ ->
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onMore(getItem(position))
                position != RecyclerView.NO_POSITION
            }
        }

        fun bind(track: StreamingTrack) {
            val context = binding.root.context
            binding.title.text = track.title
            val duration = if (track.durationMs > 0) formatStreamingTime(context, track.durationMs) else ""
            binding.subtitle.text = listOf(track.artist, duration).filter { it.isNotEmpty() }.joinToString(" · ")
            bindPlayback(track)
            binding.addToQueue.contentDescription = context.getString(R.string.streaming_track_actions_for, track.title)
            artworkRequests.loadStreamingArtwork(StreamingArtwork.track(track), binding.artwork)
                .placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art)
                .centerCrop()
                .into(binding.artwork)
        }

        fun bindPlayback(track: StreamingTrack) {
            val playing = track.id == playingId
            binding.playing.isVisible = playing
            binding.root.contentDescription = binding.root.context.getString(
                if (playing) R.string.streaming_playing_track else R.string.streaming_play_track,
                track.title, track.artist)
        }
    }

    private object TrackDiff : DiffUtil.ItemCallback<StreamingTrack>() {
        override fun areItemsTheSame(oldItem: StreamingTrack, newItem: StreamingTrack) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: StreamingTrack, newItem: StreamingTrack) = oldItem == newItem
    }

    private companion object {
        const val PLAYBACK_CHANGED = "playback"
    }
}
