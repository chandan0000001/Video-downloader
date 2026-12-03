package com.chandan.pulsetube.core.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.chandan.pulsetube.core.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class SettingsStore(context: Context) {

    private val resolver = context.applicationContext.contentResolver
    private val prefs = context.applicationContext.getSharedPreferences("pulsetube_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings = AppSettings(
        downloadSubfolder = prefs.getString("subfolder", "PulseTube") ?: "PulseTube",
        downloadTreeUri = prefs.getString("download_tree_uri", null),
        downloadTreeLabel = prefs.getString("download_tree_label", null),
        maxConcurrentDownloads = prefs.getInt("concurrent", 3).coerceIn(1, 5),
        wifiOnly = prefs.getBoolean("wifi_only", false),
        autoEmbedThumbnails = prefs.getBoolean("embed_thumbs", true)
    )

    fun setMaxConcurrentDownloads(count: Int) {
        val clamped = count.coerceIn(1, 5)
        prefs.edit().putInt("concurrent", clamped).apply()
        _settings.update { it.copy(maxConcurrentDownloads = clamped) }
    }

    fun setWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean("wifi_only", enabled).apply()
        _settings.update { it.copy(wifiOnly = enabled) }
    }

    fun setAutoEmbedThumbnails(enabled: Boolean) {
        prefs.edit().putBoolean("embed_thumbs", enabled).apply()
        _settings.update { it.copy(autoEmbedThumbnails = enabled) }
    }

    fun setDownloadFolder(tree: Uri?) {
        if (tree == null) {
            prefs.edit().remove("download_tree_uri").remove("download_tree_label").apply()
            _settings.update { it.copy(downloadTreeUri = null, downloadTreeLabel = null) }
            return
        }

        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val alreadyPersisted = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }
        resolver.takePersistableUriPermission(tree, flags)
        val label = try {
            resolver.query(
                root,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_FLAGS),
                null, null, null
            )?.use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(1) and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0) {
                    "This folder is read-only. Choose a writable folder."
                }
                cursor.getString(0)?.takeIf { it.isNotBlank() }
            } ?: error("Android could not open the selected folder.")
        } catch (e: Exception) {
            if (!alreadyPersisted) runCatching { resolver.releasePersistableUriPermission(tree, flags) }
            throw e
        }
        prefs.edit().putString("download_tree_uri", tree.toString()).putString("download_tree_label", label).apply()
        _settings.update { it.copy(downloadTreeUri = tree.toString(), downloadTreeLabel = label) }
    }
}
