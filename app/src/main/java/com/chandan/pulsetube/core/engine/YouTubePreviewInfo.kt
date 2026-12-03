package com.chandan.pulsetube.core.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Keeps recent yt-dlp metadata for the worker, including larger compatibility previews. */
internal class YouTubePreviewInfo(private val elapsedMillis: () -> Long) {
    private companion object {
        const val MAX_SOURCE_CHARS = 8_000_000
        const val MAX_CACHED_BYTES = 1_000_000
        const val MAX_PREVIEWS = 3
    }

    private data class Key(val url: String, val authenticated: Boolean)
    private data class Entry(val compressedInfo: ByteArray, val fetchedAt: Long)

    private val entries = LinkedHashMap<Key, Entry>(8, 0.75f, true)

    fun store(url: String, authenticated: Boolean, rawInfo: String): Boolean {
        if (rawInfo.isBlank() || rawInfo.length > MAX_SOURCE_CHARS) return false
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(buffer).bufferedWriter(Charsets.UTF_8).use { it.write(rawInfo) }
        val compressed = buffer.toByteArray()
        if (compressed.size > MAX_CACHED_BYTES) return false
        synchronized(this) {
            entries[Key(url, authenticated)] = Entry(compressed, elapsedMillis())
            if (entries.size > MAX_PREVIEWS) entries.remove(entries.keys.first())
        }
        return true
    }

    @Synchronized
    fun clear() = entries.clear()

    private fun getEntry(url: String, authenticated: Boolean): Entry? = synchronized(this) {
        val key = Key(url, authenticated)
        val entry = entries[key] ?: return@synchronized null
        if (elapsedMillis() - entry.fetchedAt >= 5 * 60_000L) {
            entries.remove(key)
            return@synchronized null
        }
        entry
    }

    fun get(url: String, authenticated: Boolean): String? {
        val entry = getEntry(url, authenticated) ?: return null
        return GZIPInputStream(ByteArrayInputStream(entry.compressedInfo)).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
    }
}
