package code.name.monkey.retromusic.fragments.streaming

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.ItemRetroYtHomeTrackBinding
import code.name.monkey.retromusic.databinding.ItemStreamingPlaylistBinding
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingAlbum
import code.name.monkey.retromusic.streaming.account.AccountPlaylist
import code.name.monkey.retromusic.streaming.account.AccountPlaylistKind
import code.name.monkey.retromusic.util.StreamingTypography
import code.name.monkey.retromusic.glide.streaming.StreamingArtwork
import code.name.monkey.retromusic.glide.streaming.loadStreamingArtwork
import com.bumptech.glide.Glide

class RetroYtHomeTrackAdapter(
    private val onPlay: (List<StreamingTrack>, Int) -> Unit,
    private val onMore: (StreamingTrack) -> Unit,
    private val videoStyle: Boolean = false,
    private val compact: Boolean = false
) : ListAdapter<StreamingTrack, RetroYtHomeTrackAdapter.Holder>(TrackDiff) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemRetroYtHomeTrackBinding.bind(LayoutInflater.from(parent.context).inflate(
            when {
                compact -> R.layout.item_retro_yt_quick_pick
                videoStyle -> R.layout.item_retro_yt_home_video
                else -> R.layout.item_retro_yt_home_track
            }, parent, false).also { row ->
            if (compact) {
                val density = parent.resources.displayMetrics.density
                val width = parent.width.takeIf { it > 0 } ?: parent.resources.displayMetrics.widthPixels
                row.layoutParams.width = minOf((width - 68 * density).toInt(), (280 * density).toInt())
            }
        }))
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
    override fun onViewRecycled(holder: Holder) {
        holder.clear()
        super.onViewRecycled(holder)
    }

    inner class Holder(private val binding: ItemRetroYtHomeTrackBinding) : RecyclerView.ViewHolder(binding.root) {
        private val artwork = Glide.with(binding.root)
        init {
            StreamingTypography.configureCard(binding.title, binding.subtitle)
            binding.more.isVisible = true
            binding.more.setOnClickListener {
                bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { onMore(getItem(it)) }
            }
            binding.root.setOnClickListener {
                bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { onPlay(currentList, it) }
            }
            binding.root.setOnLongClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onMore(getItem(position))
                position != RecyclerView.NO_POSITION
            }
            ViewCompat.replaceAccessibilityAction(binding.root,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
                binding.root.context.getString(R.string.streaming_track_actions)) { _, _ ->
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onMore(getItem(position))
                position != RecyclerView.NO_POSITION
            }
        }
        fun bind(track: StreamingTrack) {
            binding.more.contentDescription = binding.root.context.getString(
                R.string.streaming_track_actions_for, track.title)
            binding.title.text = track.title
            binding.subtitle.text = track.artist
            binding.root.contentDescription = binding.root.context.getString(
                R.string.streaming_play_track, track.title, track.artist)
            artwork.loadStreamingArtwork(StreamingArtwork.track(track), binding.artwork).placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art).centerCrop().into(binding.artwork)
        }
        fun clear() = artwork.clear(binding.artwork)
    }

    private object TrackDiff : DiffUtil.ItemCallback<StreamingTrack>() {
        override fun areItemsTheSame(oldItem: StreamingTrack, newItem: StreamingTrack) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: StreamingTrack, newItem: StreamingTrack) = oldItem == newItem
    }
}

data class RetroYtHomePlaylist(
    val id: String, val title: String, val thumbnailUrl: String?, val count: Int?, val account: Boolean = false,
    val artworkTrackId: String? = null
)

class RetroYtHomeAlbumAdapter(private val onOpen: (StreamingAlbum) -> Unit) :
    ListAdapter<StreamingAlbum, RetroYtHomeAlbumAdapter.Holder>(AlbumDiff) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemRetroYtHomeTrackBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
    override fun onViewRecycled(holder: Holder) {
        holder.clear()
        super.onViewRecycled(holder)
    }

    inner class Holder(private val binding: ItemRetroYtHomeTrackBinding) : RecyclerView.ViewHolder(binding.root) {
        private val artwork = Glide.with(binding.root)
        init {
            StreamingTypography.configureCard(binding.title, binding.subtitle)
            binding.root.setOnClickListener {
                bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { onOpen(getItem(it)) }
            }
        }
        fun bind(album: StreamingAlbum) {
            binding.title.text = album.title
            binding.subtitle.text = album.artist
            binding.root.contentDescription = binding.root.context.getString(R.string.retro_yt_album_open,
                album.title, album.artist)
            artwork.loadStreamingArtwork(StreamingArtwork("album:${album.id}", album.thumbnailUrl), binding.artwork).placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art).centerCrop().into(binding.artwork)
        }
        fun clear() = artwork.clear(binding.artwork)
    }

    private object AlbumDiff : DiffUtil.ItemCallback<StreamingAlbum>() {
        override fun areItemsTheSame(oldItem: StreamingAlbum, newItem: StreamingAlbum) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: StreamingAlbum, newItem: StreamingAlbum) = oldItem == newItem
    }
}

class RetroYtHomePlaylistAdapter(private val onOpen: (RetroYtHomePlaylist) -> Unit) :
    ListAdapter<RetroYtHomePlaylist, RetroYtHomePlaylistAdapter.Holder>(PlaylistDiff) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemRetroYtHomeTrackBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
    override fun onViewRecycled(holder: Holder) {
        holder.clear()
        super.onViewRecycled(holder)
    }
    inner class Holder(private val binding: ItemRetroYtHomeTrackBinding) : RecyclerView.ViewHolder(binding.root) {
        private val artwork = Glide.with(binding.root)
        init {
            StreamingTypography.configureCard(binding.title, binding.subtitle)
            binding.root.setOnClickListener {
                bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { onOpen(getItem(it)) }
            }
        }
        fun bind(playlist: RetroYtHomePlaylist) {
            binding.title.text = playlist.title
            binding.subtitle.text = playlist.count?.let {
                binding.root.resources.getQuantityString(R.plurals.streaming_discovery_song_count, it, it)
            }.orEmpty()
            binding.root.contentDescription = binding.root.context.getString(R.string.retro_yt_home_open_playlist, playlist.title)
            artwork.loadStreamingArtwork(StreamingArtwork(playlist.artworkTrackId?.let { "track:$it" }
                ?: "playlist:${playlist.id}", playlist.thumbnailUrl), binding.artwork).placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art).centerCrop().into(binding.artwork)
        }
        fun clear() = artwork.clear(binding.artwork)
    }
    private object PlaylistDiff : DiffUtil.ItemCallback<RetroYtHomePlaylist>() {
        override fun areItemsTheSame(oldItem: RetroYtHomePlaylist, newItem: RetroYtHomePlaylist) =
            oldItem.id == newItem.id && oldItem.account == newItem.account
        override fun areContentsTheSame(oldItem: RetroYtHomePlaylist, newItem: RetroYtHomePlaylist) = oldItem == newItem
    }
}

class RetroYtAccountPlaylistAdapter(private val onOpen: (AccountPlaylist) -> Unit) :
    ListAdapter<AccountPlaylist, RetroYtAccountPlaylistAdapter.Holder>(Diff) {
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
            StreamingTypography.configureCard(binding.title, binding.count)
            binding.root.setOnClickListener {
                bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { onOpen(getItem(it)) }
            }
        }
        fun bind(playlist: AccountPlaylist) {
            val context = binding.root.context
            val title = if (playlist.kind == AccountPlaylistKind.LIKED_MUSIC)
                context.getString(R.string.retro_yt_home_liked_music) else playlist.title
            binding.title.text = title
            binding.count.text = playlist.itemCount?.let {
                context.resources.getQuantityString(R.plurals.streaming_discovery_song_count, it, it)
            } ?: context.getString(R.string.account_playlist_open)
            binding.root.contentDescription = context.getString(R.string.retro_yt_home_open_playlist, title)
            artwork.loadStreamingArtwork(StreamingArtwork("account-playlist:${playlist.id}", playlist.thumbnailUrl), binding.artwork).placeholder(R.drawable.default_audio_art)
                .error(R.drawable.default_audio_art).centerCrop().into(binding.artwork)
        }
        fun clear() = artwork.clear(binding.artwork)
    }
    private object Diff : DiffUtil.ItemCallback<AccountPlaylist>() {
        override fun areItemsTheSame(oldItem: AccountPlaylist, newItem: AccountPlaylist) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: AccountPlaylist, newItem: AccountPlaylist) = oldItem == newItem
    }
}
