package code.name.monkey.retromusic.fragments.settings

import android.app.Dialog
import android.graphics.Color
import android.os.Bundle
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import code.name.monkey.appthemehelper.ThemeStore
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogGlassColorBinding
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

class GlassColorDialog : DialogFragment() {
    private var selected = Color.WHITE
    private var customTint = false
    private var transparency = PreferenceUtil.DEFAULT_GLASS_TRANSPARENCY

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        selected = savedInstanceState?.getInt(STATE_COLOR) ?: PreferenceUtil.liquidGlassTintColor
            ?: ThemeStore.accentColor(requireContext())
        customTint = savedInstanceState?.getBoolean(STATE_CUSTOM) ?: (PreferenceUtil.liquidGlassTintColor != null)
        transparency = (savedInstanceState?.getInt(STATE_TRANSPARENCY)
            ?: PreferenceUtil.liquidGlassTransparency).coerceIn(0, 100)
        val binding = DialogGlassColorBinding.inflate(layoutInflater)
        fun preview() {
            binding.colorWheel.setColor(selected)
            val tint = LiquidGlass.materialColor(requireContext(), R.color.glass_control,
                selected.takeIf { customTint }, transparency)
            binding.colorPreview.setCardBackgroundColor(tint)
            binding.less.isEnabled = transparency > 0
            binding.more.isEnabled = transparency < 100
            binding.colorPreview.strokeColor = ColorUtils.setAlphaComponent(tint, 140)
            binding.transparencyValue.text = getString(R.string.glass_transparency_value, transparency)
        }
        binding.colorHex.setText(String.format(Locale.ROOT, "%06X", selected and 0xFFFFFF))
        preview()
        binding.colorWheel.onColorChanged = { color ->
            customTint = true
            selected = color
            binding.colorHex.setText(String.format(Locale.ROOT, "%06X", color and 0xFFFFFF))
            preview()
        }
        binding.transparency.value = transparency.toFloat()
        binding.less.setOnClickListener { binding.transparency.value = (transparency - 1).coerceAtLeast(0).toFloat() }
        binding.more.setOnClickListener { binding.transparency.value = (transparency + 1).coerceAtMost(100).toFloat() }
        binding.transparency.setLabelFormatter { getString(R.string.glass_transparency_value, it.toInt()) }
        binding.transparency.addOnChangeListener { _, value, _ ->
            transparency = value.toInt()
            preview()
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.glass_material_title)
            .setView(binding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.glass_color_default) { _, _ ->
                save(null, PreferenceUtil.DEFAULT_GLASS_TRANSPARENCY)
            }
            .setPositiveButton(R.string.glass_color_apply) { _, _ ->
                save(selected.takeIf { customTint }, transparency)
            }
            .create()
        fun validHex(value: String) = value.length == 6 && value.all { it in "0123456789abcdefABCDEF" }
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).isEnabled =
                validHex(binding.colorHex.text?.toString().orEmpty())
        }
        binding.colorHex.doAfterTextChanged { value ->
            val parsed = value?.toString()?.takeIf(::validHex)?.toIntOrNull(16)
            binding.colorInput.error = if (parsed == null) getString(R.string.glass_color_invalid) else null
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.isEnabled = parsed != null
            if (parsed != null) {
                val color = parsed or (0xFF shl 24)
                if (color != selected) customTint = true
                selected = color
                preview()
            }
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_COLOR, selected)
        outState.putBoolean(STATE_CUSTOM, customTint)
        outState.putInt(STATE_TRANSPARENCY, transparency)
        super.onSaveInstanceState(outState)
    }

    private fun save(color: Int?, transparency: Int) {
        PreferenceUtil.liquidGlassTintColor = color
        PreferenceUtil.liquidGlassTransparency = transparency
        ThemeStore.markChanged(requireContext())
        val host = activity
        // Remove this fragment before the theme recreation saves its state, otherwise the
        // already-applied picker is restored on top of the new activity.
        dismiss()
        host?.window?.decorView?.post { if (!host.isFinishing && !host.isDestroyed) host.recreate() }
    }

    companion object {
        const val TAG = "glass_color"
        private const val STATE_COLOR = "selected_color"
        private const val STATE_CUSTOM = "custom_color"
        private const val STATE_TRANSPARENCY = "transparency"
    }
}
