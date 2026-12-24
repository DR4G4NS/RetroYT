package code.name.monkey.retromusic.fragments.streaming

import android.text.InputFilter
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingPlaylist
import code.name.monkey.retromusic.streaming.StreamingTrack
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal object StreamingLibraryDialogs {
    fun choosePlaylist(fragment: Fragment, library: StreamingLibraryRepository, track: StreamingTrack) {
        val playlists = library.state.value.playlists
        val labels = playlists.map { it.name } + fragment.getString(R.string.streaming_create_playlist)
        managed(fragment, MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.streaming_add_playlist)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == playlists.size) editPlaylist(fragment, library, trackToAdd = track)
                else fragment.viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        library.addToPlaylist(playlists[which].id, track)
                        fragment.view?.let { Snackbar.make(it, R.string.streaming_playlist_saved, Snackbar.LENGTH_SHORT).show() }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        fragment.view?.let { Snackbar.make(it, R.string.streaming_library_error, Snackbar.LENGTH_LONG).show() }
                    }
                }
            }.create())
    }

    fun editPlaylist(fragment: Fragment, library: StreamingLibraryRepository,
                     playlist: StreamingPlaylist? = null, trackToAdd: StreamingTrack? = null,
                     tracksToAdd: List<StreamingTrack> = emptyList()) {
        val context = fragment.requireContext()
        val padding = (24 * context.resources.displayMetrics.density).toInt()
        val input = TextInputEditText(context).apply {
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(80))
            setText(playlist?.name.orEmpty())
            setSelection(text?.length ?: 0)
        }
        val field = TextInputLayout(context).apply {
            hint = context.getString(R.string.streaming_playlist_name)
            setPadding(padding, padding / 2, padding, 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (playlist == null) R.string.streaming_create_playlist else R.string.streaming_rename_playlist)
            .setView(field).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.streaming_save, null).create()
        managed(fragment, dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text?.toString().orEmpty().trim()
            if (name.isEmpty()) {
                field.error = context.getString(R.string.streaming_playlist_name_error)
                return@setOnClickListener
            }
            field.error = null
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            fragment.viewLifecycleOwner.lifecycleScope.launch {
                try {
                    if (playlist == null) {
                        library.createPlaylist(name, tracksToAdd + listOfNotNull(trackToAdd))
                    } else library.renamePlaylist(playlist.id, name)
                    dialog.dismiss()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    field.error = context.getString(if (failure is IllegalArgumentException)
                        R.string.streaming_playlist_name_error else R.string.streaming_library_error)
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                }
            }
        }
    }

    private fun managed(fragment: Fragment, dialog: AlertDialog) {
        val lifecycle = fragment.viewLifecycleOwner.lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) dialog.dismiss() }
        lifecycle.addObserver(observer)
        dialog.setOnDismissListener { lifecycle.removeObserver(observer) }
        dialog.show()
    }
}
