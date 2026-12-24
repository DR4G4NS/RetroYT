package code.name.monkey.retromusic.fragments.streaming

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.ItemStreamingPlaylistBinding
import code.name.monkey.retromusic.streaming.StreamingPlaylist
import com.bumptech.glide.Glide
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import code.name.monkey.retromusic.glide.streaming.loadStreamingArtwork

class StreamingPlaylistAdapter(private val onOpen: (StreamingPlaylist) -> Unit) :
    ListAdapter<StreamingPlaylist, StreamingPlaylistAdapter.Holder>(Diff) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemStreamingPlaylistBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
    override fun onViewRecycled(holder: Holder) {
        holder.clear()
        super.onViewRecycled(holder)
    }
    inner class Holder(private val binding: ItemStreamingPlaylistBinding) : RecyclerView.ViewHolder(binding.root) {
        private val artwork = Glide.with(binding.root)
        init {
            binding.root.setOnClickListener {
                bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { onOpen(getItem(it)) }
            }
        }
        fun bind(playlist: StreamingPlaylist) {
            binding.title.text = playlist.name
            binding.count.text = binding.root.resources.getQuantityString(
                R.plurals.streaming_discovery_song_count, playlist.trackCount, playlist.trackCount)
            binding.root.contentDescription = binding.root.context.getString(R.string.retro_yt_home_open_playlist, playlist.name)
            artwork.loadStreamingArtwork(playlist.tracks.firstOrNull()?.let(StreamingArtwork::track), binding.artwork).placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art).centerCrop().into(binding.artwork)
        }
        fun clear() = artwork.clear(binding.artwork)
    }
    private object Diff : DiffUtil.ItemCallback<StreamingPlaylist>() {
        override fun areItemsTheSame(oldItem: StreamingPlaylist, newItem: StreamingPlaylist) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: StreamingPlaylist, newItem: StreamingPlaylist) = oldItem == newItem
    }
}
