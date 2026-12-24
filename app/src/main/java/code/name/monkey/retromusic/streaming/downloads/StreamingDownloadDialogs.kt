package code.name.monkey.retromusic.streaming.downloads

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.text.format.Formatter
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.RadioGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogStreamingDownloadQualityBinding
import code.name.monkey.retromusic.streaming.StreamingSettings
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import org.koin.android.ext.android.get
import java.util.Locale

object StreamingDownloadDialogs {
    fun choose(fragment: Fragment, track: StreamingTrack, downloads: StreamingDownloadsRepository) {
        if (fragment.view == null) return
        val context = fragment.requireContext()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && ContextCompat.checkSelfPermission(context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION")
            fragment.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 807)
            message(fragment, R.string.streaming_download_storage_permission)
            return
        }
        val loading = MaterialAlertDialogBuilder(context).setTitle(R.string.streaming_download_choose)
            .setMessage(R.string.streaming_download_loading).setView(ProgressBar(context).apply {
                setPadding(0, 16, 0, 16)
            }).setNegativeButton(android.R.string.cancel, null).create()
        var loadingJob: Job? = null
        managed(fragment, loading) { loadingJob?.cancel() }
        loadingJob = fragment.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val options = downloads.options(track)
                if (!loading.isShowing) return@launch
                loadingJob = null
                loading.dismiss()
                if (options.isEmpty()) { message(fragment, R.string.streaming_download_unavailable); return@launch }
                val groups = listOf(
                    R.string.streaming_download_original to options.filter { !it.isVideo && !it.isMp3 },
                    R.string.streaming_download_mp3 to options.filter { it.isMp3 },
                    R.string.streaming_download_video to options.filter { it.isVideo }
                ).filter { it.second.isNotEmpty() }
                managed(fragment, MaterialAlertDialogBuilder(context).setTitle(R.string.streaming_download_choose)
                    .setItems(groups.map { context.getString(it.first) }.toTypedArray()) { _, index ->
                        chooseQuality(fragment, track, downloads, groups[index].second)
                    }.setNegativeButton(android.R.string.cancel, null).create())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                loadingJob = null
                loading.dismiss()
                message(fragment, R.string.streaming_download_failed)
            }
        }
    }

    private fun chooseQuality(fragment: Fragment, track: StreamingTrack, downloads: StreamingDownloadsRepository,
                              options: List<StreamingDownloadChoice>) {
        val context = fragment.requireContext()
        val settings = fragment.get<StreamingSettings>()
        if (options.isEmpty()) return
        val binding = DialogStreamingDownloadQualityBinding.inflate(fragment.layoutInflater)
        binding.trackTitle.text = track.title
        binding.wifi.isChecked = settings.downloadsWifiOnly.value
        binding.notice.text = if (options.first().isMp3)
            context.getString(R.string.streaming_download_mp3_notice, options.first().bitrateKbps)
        else context.getString(R.string.streaming_download_native_notice)
        binding.destination.text = context.getString(R.string.streaming_download_destination, StreamingDownloadFiles.RELATIVE_PATH)
        var selected = if (options.first().isMp3) options.indexOfFirst { it.mp3BitrateKbps == 192 }.coerceAtLeast(0)
            else options.lastIndex
        val touchHeight = (48 * context.resources.displayMetrics.density).toInt()
        val verticalPadding = (8 * context.resources.displayMetrics.density).toInt()
        options.forEachIndexed { index, choice ->
            val option = MaterialRadioButton(context).apply {
                id = View.generateViewId()
                val size = StreamingDownloadFiles.estimatedBytes(track.durationMs, choice)
                text = if (size != null) context.getString(R.string.streaming_download_estimate,
                    label(context, choice), Formatter.formatShortFileSize(context, size)) else label(context, choice)
                minimumHeight = touchHeight
                setPadding(paddingLeft, verticalPadding, paddingRight, verticalPadding)
                setOnCheckedChangeListener { _, checked -> if (checked) selected = index }
            }
            binding.qualities.addView(option, RadioGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (index == selected) binding.qualities.check(option.id)
        }
        // One scrollable body lets long notices, format lists and large text share the
        // available height. AlertDialog keeps its native action bar outside that body.
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.streaming_download_quality)
            .setView(binding.root).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.streaming_download, null).create()
        managed(fragment, dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            binding.error.isVisible = false
            binding.wifi.isEnabled = false
            binding.qualities.children.forEach { it.isEnabled = false }
            val choice = options[selected]
            val wifiOnly = binding.wifi.isChecked
            fragment.viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val id = downloads.enqueue(track, choice, wifiOnly)
                    settings.setDownloadsWifiOnly(wifiOnly)
                    val saved = downloads.records().any { it.workId == id && it.uri != null }
                    dialog.dismiss()
                    fragment.view?.let { Snackbar.make(it, if (saved) R.string.streaming_download_saved
                        else R.string.streaming_download_queued, Snackbar.LENGTH_LONG)
                        .setAction(R.string.streaming_downloads_tab) { StreamingDownloadsSheet.show(fragment.parentFragmentManager) }.show() }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                    binding.wifi.isEnabled = true
                    binding.qualities.children.forEach { it.isEnabled = true }
                    binding.error.isVisible = true
                    binding.root.post { binding.root.smoothScrollTo(0, binding.error.bottom) }
                }
            }
        }
    }

    internal fun label(context: Context, choice: StreamingDownloadChoice): String = when {
        choice.isMp3 -> context.getString(R.string.streaming_download_mp3_quality, choice.mp3BitrateKbps)
        choice.isVideo && choice.fps > 0 -> context.getString(R.string.streaming_download_video_frame_quality, choice.height, choice.fps)
        choice.isVideo -> context.getString(R.string.streaming_download_video_quality, choice.height)
        choice.bitrateKbps > 0 -> context.getString(R.string.streaming_download_audio_quality,
            choice.extension.uppercase(Locale.ROOT), choice.bitrateKbps)
        else -> context.getString(R.string.streaming_download_audio_unknown, choice.extension.uppercase(Locale.ROOT))
    }

    private fun managed(fragment: Fragment, dialog: AlertDialog, dismissed: () -> Unit = {}) {
        val lifecycle = fragment.viewLifecycleOwner.lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) dialog.dismiss() }
        lifecycle.addObserver(observer)
        dialog.setOnDismissListener { lifecycle.removeObserver(observer); dismissed() }
        dialog.show()
        LiquidGlass.configureDialog(dialog.window)
    }

    private fun message(fragment: Fragment, resource: Int) {
        fragment.view?.let { Snackbar.make(it, resource, Snackbar.LENGTH_LONG).show() }
    }
}
