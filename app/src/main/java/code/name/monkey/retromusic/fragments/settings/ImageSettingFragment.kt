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
package code.name.monkey.retromusic.fragments.settings

import android.os.Bundle
import android.content.Intent
import android.text.InputType
import android.text.InputFilter
import android.os.Build
import android.view.WindowManager
import android.widget.EditText
import androidx.core.net.toUri
import code.name.monkey.retromusic.metadata.LastFmSettingsViewModel
import code.name.monkey.retromusic.metadata.isLastFmKey
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koin.androidx.viewmodel.ext.android.viewModel
import android.view.View
import androidx.preference.Preference
import code.name.monkey.retromusic.AUTO_DOWNLOAD_IMAGES_POLICY
import code.name.monkey.retromusic.R

/**
 * @author Hemanth S (h4h13).
 */

class ImageSettingFragment : AbsSettingsFragment() {
    private val keys: LastFmSettingsViewModel by viewModel()
    override fun invalidateSettings() {
        val autoDownloadImagesPolicy: Preference = findPreference(AUTO_DOWNLOAD_IMAGES_POLICY)!!
        setSummary(autoDownloadImagesPolicy)
        findPreference<Preference>("lastfm_personal_key")?.setOnPreferenceClickListener {
            showKeyDialog()
            true
        }
        findPreference<Preference>("metadata_privacy")?.setOnPreferenceClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/DR4G4NS/RetroYT/blob/main/docs/PRIVACY.md".toUri()))
            true
        }
        autoDownloadImagesPolicy.setOnPreferenceChangeListener { _, o ->
            setSummary(autoDownloadImagesPolicy, o)
            true
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_images)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        keys.status.observe(viewLifecycleOwner) { state ->
            findPreference<Preference>("lastfm_personal_key")?.apply {
                isEnabled = state != LastFmSettingsViewModel.Status.LOADING
                setSummary(when (state) {
                    LastFmSettingsViewModel.Status.LOADING -> R.string.metadata_loading
                    LastFmSettingsViewModel.Status.CONFIGURED -> R.string.lastfm_configured
                    LastFmSettingsViewModel.Status.FAILED -> R.string.lastfm_key_failed
                    else -> R.string.lastfm_disabled
                })
            }
        }
        val preference: Preference? = findPreference(AUTO_DOWNLOAD_IMAGES_POLICY)
        preference?.let { setSummary(it) }
    }
    private fun showKeyDialog() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.lastfm_key_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(64))
            isSaveEnabled = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setSingleLine(true)
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lastfm_optional_title).setMessage(R.string.lastfm_key_description)
            .setView(input).setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.lastfm_key_remove) { _, _ -> keys.clear() }
            .setPositiveButton(R.string.save, null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { input.text?.clear() }
        dialog.show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().trim()
            if (!isLastFmKey(value)) input.error = getString(R.string.lastfm_key_invalid) else {
                keys.save(value)
                input.text?.clear()
                dialog.dismiss()
            }
        }
        viewLifecycleOwner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                dialog.dismiss()
                owner.lifecycle.removeObserver(this)
            }
        })
    }
}
