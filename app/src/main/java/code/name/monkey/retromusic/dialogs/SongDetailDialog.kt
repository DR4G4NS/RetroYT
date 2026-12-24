/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */

package code.name.monkey.retromusic.dialogs

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.text.Spanned
import android.text.TextUtils
import android.text.format.Formatter
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.core.text.parseAsHtml
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import code.name.monkey.retromusic.EXTRA_SONG
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogFileDetailsBinding
import code.name.monkey.retromusic.extensions.colorButtons
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.AudioMetadataReader
import code.name.monkey.retromusic.util.MusicUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SongDetailDialog : DialogFragment() {
    private var detailsJob: Job? = null
    private var detailsBinding: DialogFileDetailsBinding? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context: Context = requireContext()
        val binding = DialogFileDetailsBinding.inflate(layoutInflater)
        detailsBinding = binding
        val song = BundleCompat.getParcelable(requireArguments(), EXTRA_SONG, Song::class.java)
        with(binding) {
            fileName.text = makeTextWithTitle(context, R.string.label_file_name, song?.title ?: "—")
            filePath.text = makeTextWithTitle(context, R.string.label_file_path, "—")
            fileSize.text = makeTextWithTitle(context, R.string.label_file_size, "—")
            dateModified.text = makeTextWithTitle(context, R.string.label_last_modified, "—")
            fileFormat.text = makeTextWithTitle(context, R.string.label_file_format, "—")
            trackLength.text = makeTextWithTitle(context, R.string.label_track_length,
                song?.duration?.takeIf { it > 0L }?.let(MusicUtil::getReadableDurationString) ?: "—")
            bitrate.text = makeTextWithTitle(context, R.string.label_bit_rate, "—")
            samplingRate.text = makeTextWithTitle(context, R.string.label_sampling_rate, "—")
        }
        if (song != null) {
            detailsJob = lifecycleScope.launch {
                val info = withContext(Dispatchers.IO) { AudioMetadataReader.read(song) }
                if (detailsBinding !== binding) return@launch
                with(binding) {
                    fileName.text = makeTextWithTitle(context, R.string.label_file_name, info.name)
                    filePath.text = makeTextWithTitle(context, R.string.label_file_path, info.path ?: "—")
                    fileSize.text = makeTextWithTitle(context, R.string.label_file_size,
                        info.sizeBytes?.let { Formatter.formatFileSize(context, it) } ?: "—")
                    dateModified.text = makeTextWithTitle(context, R.string.label_last_modified,
                        info.modifiedAt?.takeIf { it > 0L }?.let(MusicUtil::getDateModifiedString) ?: "—")
                    fileFormat.text = makeTextWithTitle(context, R.string.label_file_format, info.quality.format ?: "—")
                    trackLength.text = makeTextWithTitle(context, R.string.label_track_length,
                        info.quality.durationMs?.let(MusicUtil::getReadableDurationString) ?: "—")
                    bitrate.text = makeTextWithTitle(context, R.string.label_bit_rate, info.quality.bitrateLabel())
                    samplingRate.text = makeTextWithTitle(context, R.string.label_sampling_rate, info.quality.sampleRateLabel())
                }
            }
        }
        return materialDialog(R.string.action_details)
            .setPositiveButton(android.R.string.ok, null)
            .setView(binding.root)
            .create()
            .colorButtons()
    }

    override fun onDestroyView() {
        detailsJob?.cancel()
        detailsJob = null
        detailsBinding = null
        super.onDestroyView()
    }

    companion object {
        fun create(song: Song): SongDetailDialog = SongDetailDialog().apply {
            arguments = bundleOf(EXTRA_SONG to song)
        }

        private fun makeTextWithTitle(context: Context, titleResId: Int, text: String): Spanned =
            ("<b>" + TextUtils.htmlEncode(context.getString(titleResId)) + ": </b>" +
                TextUtils.htmlEncode(text)).parseAsHtml()
    }
}
