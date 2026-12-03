package com.chandan.pulsetube.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.chandan.pulsetube.core.model.DownloadRecord
import com.chandan.pulsetube.core.model.DownloadStage
import com.chandan.pulsetube.core.model.SearchResultItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PulseDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "pulsetube.db", null, 2) {

    private val _downloads = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val downloads: StateFlow<List<DownloadRecord>> = _downloads.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<SearchResultItem>>(emptyList())
    val recentSearches: StateFlow<List<SearchResultItem>> = _recentSearches.asStateFlow()

    init {
        refreshAll()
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
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS recent_searches (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                subtitle TEXT NOT NULL,
                duration_text TEXT NOT NULL,
                platform_name TEXT NOT NULL,
                url TEXT NOT NULL,
                thumbnail_url TEXT,
                updated_at_millis INTEGER NOT NULL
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
        writableDatabase.insertWithOnConflict("download_records", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _downloads.value = queryDownloads()
    }

    @Synchronized
    fun deleteDownload(id: String) {
        writableDatabase.delete("download_records", "id = ?", arrayOf(id))
        _downloads.value = queryDownloads()
    }

    @Synchronized
    fun markInterruptedActiveAsFailed() {
        val values = ContentValues().apply {
            put("stage_name", DownloadStage.FAILED.name)
            put("error_message", "Download interrupted when app closed. Tap Retry.")
        }
        writableDatabase.update(
            "download_records",
            values,
            "stage_name IN (?, ?, ?, ?, ?)",
            arrayOf(
                DownloadStage.QUEUED.name,
                DownloadStage.DOWNLOADING.name,
                DownloadStage.DOWNLOADING_AUDIO.name,
                DownloadStage.MERGING_FFMPEG.name,
                DownloadStage.SAVING.name
            )
        )
        _downloads.value = queryDownloads()
    }

    @Synchronized
    fun saveRecentSearch(item: SearchResultItem) {
        val values = ContentValues().apply {
            put("id", item.id)
            put("title", item.title)
            put("subtitle", item.subtitle)
            put("duration_text", item.durationText)
            put("platform_name", item.platformName)
            put("url", item.url)
            put("thumbnail_url", item.thumbnailUrl)
            put("updated_at_millis", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("recent_searches", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL(
            """
            DELETE FROM recent_searches WHERE id NOT IN (
                SELECT id FROM recent_searches ORDER BY updated_at_millis DESC LIMIT 20
            )
            """.trimIndent()
        )
        _recentSearches.value = queryRecentSearches()
    }

    @Synchronized
    fun deleteRecentSearch(id: String) {
        writableDatabase.delete("recent_searches", "id = ?", arrayOf(id))
        _recentSearches.value = queryRecentSearches()
    }

    @Synchronized
    fun deleteRecentSearches(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val placeholders = ids.joinToString(",") { "?" }
        writableDatabase.delete("recent_searches", "id IN ($placeholders)", ids.toTypedArray())
        _recentSearches.value = queryRecentSearches()
    }

    @Synchronized
    fun clearRecentSearches() {
        writableDatabase.delete("recent_searches", null, null)
        _recentSearches.value = emptyList()
    }

    @Synchronized
    fun refreshAll() {
        _downloads.value = queryDownloads()
        _recentSearches.value = queryRecentSearches()
    }

    private fun queryDownloads(): List<DownloadRecord> {
        val list = mutableListOf<DownloadRecord>()
        readableDatabase.rawQuery(
            "SELECT * FROM download_records ORDER BY created_at_millis DESC LIMIT 100",
            null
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

    private fun queryRecentSearches(): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        readableDatabase.rawQuery(
            "SELECT * FROM recent_searches ORDER BY updated_at_millis DESC LIMIT 15",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += SearchResultItem(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    title = c.getString(c.getColumnIndexOrThrow("title")),
                    subtitle = c.getString(c.getColumnIndexOrThrow("subtitle")),
                    durationText = c.getString(c.getColumnIndexOrThrow("duration_text")),
                    platformName = c.getString(c.getColumnIndexOrThrow("platform_name")),
                    url = c.getString(c.getColumnIndexOrThrow("url")),
                    thumbnailUrl = c.getString(c.getColumnIndexOrThrow("thumbnail_url"))
                )
            }
        }
        return list
    }
}
