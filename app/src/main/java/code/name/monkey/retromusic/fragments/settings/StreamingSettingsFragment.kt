package code.name.monkey.retromusic.fragments.settings

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.TwoStatePreference
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.fragments.streaming.RetroEqualizerDialog
import code.name.monkey.retromusic.streaming.StreamingQuality
import code.name.monkey.retromusic.streaming.StreamingSettings
import code.name.monkey.retromusic.streaming.StreamingPlaybackCache
import code.name.monkey.retromusic.streaming.StreamingRepository
import code.name.monkey.retromusic.streaming.account.StreamingAccountDialog
import code.name.monkey.retromusic.streaming.downloads.StreamingMp3Engine
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

/** Uses the same shared settings instance as playback, downloads and the RetroYT player. */
class StreamingSettingsFragment : AbsSettingsFragment() {
    private val settings: StreamingSettings by inject()
    private val playbackCache: StreamingPlaybackCache by inject()
    private val repository: StreamingRepository by inject()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_streaming)
    }

    override fun invalidateSettings() {
        findPreference<Preference>("retro_yt_equalizer")?.setOnPreferenceClickListener {
            RetroEqualizerDialog().show(childFragmentManager, "retro_equalizer")
            true
        }
        bindQuality("retro_yt_quality", settings.quality.value, settings::setQuality)
        bindQuality("retro_yt_mobile_quality", settings.mobileQuality.value, settings::setMobileQuality)
        bindSwitch("retro_yt_data_saver", settings.dataSaver.value, settings::setDataSaver)
        bindSwitch("retro_yt_downloads_wifi", settings.downloadsWifiOnly.value, settings::setDownloadsWifiOnly)
        findPreference<ListPreference>("retro_yt_mp3_engine")?.apply {
            value = settings.mp3Engine.value.name
            summaryProvider = Preference.SummaryProvider<ListPreference> { preference ->
                val detail = if (StreamingMp3Engine.fromName(preference.value) == StreamingMp3Engine.FAST)
                    R.string.streaming_settings_mp3_fast_summary else R.string.streaming_settings_mp3_fidelity_summary
                "${preference.entry}. ${getString(detail)}"
            }
            setOnPreferenceChangeListener { _, selected ->
                settings.setMp3Engine(StreamingMp3Engine.fromName(selected as? String))
                true
            }
        }
        bindSwitch("retro_yt_startup", settings.streamingPreferred.value, settings::setStreamingPreferred)
        findPreference<Preference>("retro_yt_account")?.setOnPreferenceClickListener {
            StreamingAccountDialog().show(childFragmentManager, StreamingAccountDialog.TAG)
            true
        }
        findPreference<Preference>("retro_yt_clear_cache")?.setOnPreferenceClickListener { preference ->
            preference.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val cleared = withContext(Dispatchers.IO) {
                        repository.clearCache()
                        playbackCache.clear()
                    }
                    view?.let { Snackbar.make(it, if (cleared) R.string.streaming_cache_cleared
                        else R.string.streaming_cache_clear_failed, Snackbar.LENGTH_LONG).show() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    view?.let { Snackbar.make(it, R.string.streaming_cache_clear_failed, Snackbar.LENGTH_LONG).show() }
                } finally {
                    preference.isEnabled = true
                }
            }
            true
        }
    }

    private fun bindQuality(key: String, current: StreamingQuality, setter: (StreamingQuality) -> Unit) {
        findPreference<ListPreference>(key)?.apply {
            value = current.name
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, newValue ->
                StreamingQuality.fromName(newValue as? String)?.let(setter) != null
            }
        }
    }

    private fun bindSwitch(key: String, current: Boolean, setter: (Boolean) -> Unit) {
        findPreference<TwoStatePreference>(key)?.apply {
            isChecked = current
            setOnPreferenceChangeListener { _, value -> setter(value as Boolean); true }
        }
    }
}
