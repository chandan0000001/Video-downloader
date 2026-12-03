package com.chandan.pulsetube.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.chandan.pulsetube.core.model.DownloadRecord
import com.chandan.pulsetube.core.model.DownloadStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PulseDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "pulsetube.db", null, 2) {

    private val _downloads = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val downloads: StateFlow<List<DownloadRecord>> = _downloads.asStateFlow()

    init {
        _downloads.value = queryDownloads()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS download_records (
                id TEXT PRIMARY KEY,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                uploader TEXT NOT NULL,
                platform_name TEXT NOT NULL,
                media_mode TEXT NOT NULL,
                format_label TEXT NOT NULL,
                quality_tag TEXT NOT NULL,
                thumbnail_url TEXT,
                stage_name TEXT NOT NULL,
                progress_percent REAL NOT NULL,
                speed_text TEXT NOT NULL,
                eta_seconds INTEGER NOT NULL,
                file_size_text TEXT NOT NULL,
                saved_folder_label TEXT NOT NULL,
                saved_uri_string TEXT,
                local_temp_path TEXT,
                error_message TEXT,
                created_at_millis INTEGER NOT NULL,
                saved_media_json TEXT
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE download_records ADD COLUMN saved_media_json TEXT")
            }
        }
    }

    @Synchronized
    fun upsertDownload(record: DownloadRecord) {
        writeDownload(record)
        val existing = _downloads.value
        _downloads.value = (listOf(record) + existing.filterNot { it.id == record.id })
            .sortedByDescending { it.createdAtMillis }
    }

    @Synchronized
    fun hasActiveDownload(id: String): Boolean =
        _downloads.value.any { it.id == id && !it.stage.isTerminal }

    @Synchronized
    fun updateActiveDownload(
        id: String,
        persistProgress: Boolean = true,
        transform: (DownloadRecord) -> DownloadRecord
    ): Boolean {
        val previous = _downloads.value
        val index = previous.indexOfFirst { it.id == id && !it.stage.isTerminal }
        if (index == -1) return false
        val current = previous[index]
        val updated = transform(current)
        if (updated == current) return true
        if (persistProgress || updated.stage != current.stage) writeDownload(updated)
        _downloads.value = previous.toMutableList().apply { this[index] = updated }
        return true
    }

    private fun writeDownload(record: DownloadRecord) {
        val values = ContentValues().apply {
            put("id", record.id)
            put("url", record.url)
            put("title", record.title)
            put("uploader", record.uploader)
            put("platform_name", record.platformName)
            put("media_mode", record.mediaMode)
            put("format_label", record.formatLabel)
            put("quality_tag", record.qualityTag)
            put("thumbnail_url", record.thumbnailUrl)
            put("stage_name", record.stageName)
            put("progress_percent", record.progressPercent)
            put("speed_text", record.speedText)
            put("eta_seconds", record.etaSeconds)
            put("file_size_text", record.fileSizeText)
            put("saved_folder_label", record.savedFolderLabel)
            put("saved_uri_string", record.savedUriString)
            put("local_temp_path", record.localTempPath)
            put("error_message", record.errorMessage)
            put("created_at_millis", record.createdAtMillis)
            put("saved_media_json", record.savedMediaJson)
        }
        check(writableDatabase.insertWithOnConflict("download_records", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
            "Unable to save the download record."
        }
    }

    @Synchronized
    fun deleteDownload(id: String) {
        writableDatabase.delete("download_records", "id = ?", arrayOf(id))
        _downloads.value = _downloads.value.filterNot { it.id == id }
    }

    private fun queryDownloads(): List<DownloadRecord> {
        val list = mutableListOf<DownloadRecord>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM download_records
            WHERE stage_name NOT IN (?, ?, ?) OR id IN (
                SELECT id FROM download_records ORDER BY created_at_millis DESC LIMIT 100
            )
            ORDER BY created_at_millis DESC
            """.trimIndent(),
            arrayOf(DownloadStage.COMPLETED.name, DownloadStage.FAILED.name, DownloadStage.CANCELLED.name)
        ).use { c ->
            while (c.moveToNext()) {
                val mediaJsonIdx = c.getColumnIndex("saved_media_json")
                list += DownloadRecord(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    url = c.getString(c.getColumnIndexOrThrow("url")),
                    title = c.getString(c.getColumnIndexOrThrow("title")),
                    uploader = c.getString(c.getColumnIndexOrThrow("uploader")),
                    platformName = c.getString(c.getColumnIndexOrThrow("platform_name")),
                    mediaMode = c.getString(c.getColumnIndexOrThrow("media_mode")),
                    formatLabel = c.getString(c.getColumnIndexOrThrow("format_label")),
                    qualityTag = c.getString(c.getColumnIndexOrThrow("quality_tag")),
                    thumbnailUrl = c.getString(c.getColumnIndexOrThrow("thumbnail_url")),
                    stageName = c.getString(c.getColumnIndexOrThrow("stage_name")),
                    progressPercent = c.getFloat(c.getColumnIndexOrThrow("progress_percent")),
                    speedText = c.getString(c.getColumnIndexOrThrow("speed_text")),
                    etaSeconds = c.getLong(c.getColumnIndexOrThrow("eta_seconds")),
                    fileSizeText = c.getString(c.getColumnIndexOrThrow("file_size_text")),
                    savedFolderLabel = c.getString(c.getColumnIndexOrThrow("saved_folder_label")),
                    savedUriString = c.getString(c.getColumnIndexOrThrow("saved_uri_string")),
                    localTempPath = c.getString(c.getColumnIndexOrThrow("local_temp_path")),
                    errorMessage = c.getString(c.getColumnIndexOrThrow("error_message")),
                    createdAtMillis = c.getLong(c.getColumnIndexOrThrow("created_at_millis")),
                    savedMediaJson = if (mediaJsonIdx >= 0) c.getString(mediaJsonIdx) else null
                )
            }
        }
        return list
    }
}
