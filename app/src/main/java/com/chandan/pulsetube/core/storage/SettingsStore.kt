package com.chandan.pulsetube.core.storage

import android.content.Context
import com.chandan.pulsetube.core.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("pulsetube_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings = AppSettings(
        downloadSubfolder = prefs.getString("subfolder", "PulseTube") ?: "PulseTube",
        maxConcurrentDownloads = prefs.getInt("concurrent", 3).coerceIn(1, 5),
        wifiOnly = prefs.getBoolean("wifi_only", false),
        autoEmbedThumbnails = prefs.getBoolean("embed_thumbs", true)
    )

    fun setMaxConcurrentDownloads(count: Int) {
        val clamped = count.coerceIn(1, 5)
        prefs.edit().putInt("concurrent", clamped).apply()
        _settings.value = _settings.value.copy(maxConcurrentDownloads = clamped)
    }

    fun setWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean("wifi_only", enabled).apply()
        _settings.value = _settings.value.copy(wifiOnly = enabled)
    }

    fun setAutoEmbedThumbnails(enabled: Boolean) {
        prefs.edit().putBoolean("embed_thumbs", enabled).apply()
        _settings.value = _settings.value.copy(autoEmbedThumbnails = enabled)
    }

    fun setDownloadSubfolder(name: String) {
        val clean = name.trim().replace(Regex("[^a-zA-Z0-9_-]"), "").ifEmpty { "PulseTube" }
        prefs.edit().putString("subfolder", clean).apply()
        _settings.value = _settings.value.copy(downloadSubfolder = clean)
    }
}
