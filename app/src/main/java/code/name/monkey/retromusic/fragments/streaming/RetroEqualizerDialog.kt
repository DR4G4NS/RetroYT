package code.name.monkey.retromusic.fragments.streaming

import android.app.Dialog
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogRetroEqualizerBinding
import code.name.monkey.retromusic.databinding.RowRetroEqualizerBandBinding
import code.name.monkey.retromusic.streaming.RetroEqualizer
import code.name.monkey.retromusic.streaming.equalizerFrequencies
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koin.android.ext.android.inject

class RetroEqualizerDialog : DialogFragment() {
    private val settings: RetroEqualizer by inject()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = MaterialAlertDialogBuilder(requireContext())
        val inflater = android.view.LayoutInflater.from(builder.context)
        val binding = DialogRetroEqualizerBinding.inflate(inflater)
        val rows = equalizerFrequencies.mapIndexed { index, hz ->
            val row = RowRetroEqualizerBandBinding.inflate(inflater, binding.bands, true)
            val name = getString(R.string.retro_eq_frequency, hz)
            row.gain.id = View.generateViewId()
            row.gain.contentDescription = name
            row.gain.setLabelFormatter { getString(R.string.retro_eq_gain, it.toInt()) }
            row.gain.addOnChangeListener { _, value, fromUser ->
                val db = value.toInt()
                row.bandLabel.text = getString(R.string.retro_eq_band, name, getString(R.string.retro_eq_gain, db))
                if (fromUser) {
                    val curve = settings.curve
                    settings.update(curve.copy(gains = curve.gains.toMutableList().apply { set(index, db) }))
                }
            }
            row.bandLabel.text = getString(R.string.retro_eq_band, name,
                getString(R.string.retro_eq_gain, settings.curve.gains[index]))
            row.gain.value = settings.curve.gains[index].toFloat()
            row.gain.isEnabled = settings.curve.enabled
            row
        }
        binding.enableEqualizer.isChecked = settings.curve.enabled
        binding.enableEqualizer.setOnCheckedChangeListener { _, checked ->
            settings.update(settings.curve.copy(enabled = checked))
            rows.forEach { it.gain.isEnabled = checked }
        }
        val dialog = builder.setTitle(R.string.equalizer)
            .setView(binding.root)
            .setNeutralButton(R.string.reset_action, null)
            .setPositiveButton(R.string.done, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                settings.update(settings.curve.copy(gains = List(rows.size) { 0 }))
                rows.forEach { it.gain.value = 0f }
            }
        }
        return dialog
    }
}
