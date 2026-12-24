package code.name.monkey.retromusic.streaming.account

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.ItemStreamingAccountPlaylistBinding

internal class AccountPlaylistAdapter(private val onOpen: (AccountPlaylist) -> Unit) :
    ListAdapter<AccountPlaylist, AccountPlaylistAdapter.Holder>(object : DiffUtil.ItemCallback<AccountPlaylist>() {
        override fun areItemsTheSame(oldItem: AccountPlaylist, newItem: AccountPlaylist) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: AccountPlaylist, newItem: AccountPlaylist) = oldItem == newItem
    }) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        ItemStreamingAccountPlaylistBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val binding: ItemStreamingAccountPlaylistBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(playlist: AccountPlaylist) {
            val title = if (playlist.kind == AccountPlaylistKind.LIKED_MUSIC) binding.root.context.getString(R.string.account_liked_music) else playlist.title
            binding.accountPlaylistTitle.text = title
            binding.accountPlaylistDetail.text = playlist.itemCount?.let {
                binding.root.resources.getQuantityString(R.plurals.account_playlist_tracks, it, it)
            } ?: binding.root.context.getString(R.string.account_playlist_open)
            binding.root.contentDescription = binding.root.context.getString(
                R.string.account_open_playlist_accessibility, title
            )
            binding.root.setOnClickListener { onOpen(playlist) }
        }
    }
}
