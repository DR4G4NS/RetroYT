package code.name.monkey.retromusic.streaming

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import code.name.monkey.retromusic.streaming.downloads.StreamingMp3Engine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Small settings only. Queue/library data is owned by StreamingLibraryRepository. */
class StreamingSettings(context: Context) {
    internal val displayHeight = context.resources.displayMetrics.run { minOf(widthPixels, heightPixels) }
    private val preferences = context.applicationContext
        .getSharedPreferences("streaming_settings", Context.MODE_PRIVATE)
    private val connectivity = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val selectedQuality = MutableStateFlow(
        StreamingQuality.fromName(preferences.getString("quality", null)) ?: StreamingQuality.AUTO
    )
    val quality: StateFlow<StreamingQuality> = selectedQuality.asStateFlow()
    private val preferredStreaming = MutableStateFlow(preferences.getBoolean("streaming_preferred", false))
    val streamingPreferred: StateFlow<Boolean> = preferredStreaming.asStateFlow()
    private val automaticFavorites = MutableStateFlow(preferences.getBoolean("automatic_favorite_sync", true))
    val automaticFavoriteSync: StateFlow<Boolean> = automaticFavorites.asStateFlow()
    private val selectedMobileQuality = MutableStateFlow(
        streamingStoredMobileQuality(preferences.getString("mobile_quality", null))
    )
    val mobileQuality: StateFlow<StreamingQuality> = selectedMobileQuality.asStateFlow()
    private val selectedDataSaver = MutableStateFlow(preferences.getBoolean("data_saver", false))
    val dataSaver: StateFlow<Boolean> = selectedDataSaver.asStateFlow()
    private val wifiDownloads = MutableStateFlow(preferences.getBoolean("downloads_wifi_only", true))
    val downloadsWifiOnly: StateFlow<Boolean> = wifiDownloads.asStateFlow()
    private val selectedMp3Engine = MutableStateFlow(
        StreamingMp3Engine.fromName(preferences.getString("mp3_engine", null))
    )
    val mp3Engine: StateFlow<StreamingMp3Engine> = selectedMp3Engine.asStateFlow()

    fun setQuality(quality: StreamingQuality) {
        if (selectedQuality.value == quality) return
        selectedQuality.value = quality
        preferences.edit().putString("quality", quality.name).apply()
    }

    fun setStreamingPreferred(preferred: Boolean) {
        if (preferredStreaming.value == preferred) return
        preferredStreaming.value = preferred
        preferences.edit().putBoolean("streaming_preferred", preferred).apply()
    }

    fun setAutomaticFavoriteSync(enabled: Boolean) {
        if (automaticFavorites.value == enabled) return
        automaticFavorites.value = enabled
        preferences.edit().putBoolean("automatic_favorite_sync", enabled).apply()
    }

    fun setMobileQuality(quality: StreamingQuality) {
        if (quality == StreamingQuality.AUTO || selectedMobileQuality.value == quality) return
        selectedMobileQuality.value = quality
        preferences.edit().putString("mobile_quality", quality.name).apply()
    }

    fun setDataSaver(enabled: Boolean) {
        selectedDataSaver.value = enabled
        preferences.edit().putBoolean("data_saver", enabled).apply()
    }

    fun setDownloadsWifiOnly(enabled: Boolean) {
        wifiDownloads.value = enabled
        preferences.edit().putBoolean("downloads_wifi_only", enabled).apply()
    }

    fun setMp3Engine(engine: StreamingMp3Engine) {
        if (selectedMp3Engine.value == engine) return
        selectedMp3Engine.value = engine
        preferences.edit().putString("mp3_engine", engine.name).apply()
    }

    /** AUTO is evaluated at the next load, including seeks/retries after a connection change. */
    fun effectiveQuality(): StreamingQuality {
        val metered = connectivity.isActiveNetworkMetered
        val restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && metered &&
            connectivity.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        return effectiveStreamingQuality(quality.value, selectedMobileQuality.value,
            metered, selectedDataSaver.value || restricted)
    }

    internal fun hasNetwork() = connectivity.activeNetwork != null

    fun onUnmeteredWifi(): Boolean = !connectivity.isActiveNetworkMetered &&
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true

    fun isMetered(): Boolean = connectivity.isActiveNetworkMetered
}

/** A new installation starts at high quality; explicit choices survive upgrades unchanged. */
internal fun streamingStoredMobileQuality(value: String?): StreamingQuality =
    StreamingQuality.fromName(value)?.takeUnless { it == StreamingQuality.AUTO } ?: StreamingQuality.HIGH

/** Pure policy shared by audio/video; explicit saver and Android's restriction take precedence. */
internal fun effectiveStreamingQuality(
    selected: StreamingQuality,
    mobile: StreamingQuality,
    metered: Boolean,
    dataSaver: Boolean
): StreamingQuality = when {
    dataSaver -> StreamingQuality.DATA_SAVER
    selected != StreamingQuality.AUTO -> selected
    !metered -> StreamingQuality.MAXIMUM
    mobile == StreamingQuality.AUTO -> StreamingQuality.DATA_SAVER
    else -> mobile
}
