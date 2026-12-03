package com.chandan.pulsetube.core.cookies

import android.content.Context
import android.webkit.CookieManager
import com.chandan.pulsetube.core.model.CookieAccountStatus
import com.chandan.pulsetube.core.model.MediaPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class CapturedCookieEntry(
    val domain: String,
    val includeSubdomains: Boolean,
    val path: String,
    val secure: Boolean,
    val expiresEpochSeconds: Long,
    val name: String,
    val value: String
)

object CookieFormatter {

    private val IG_REQUIRED_TOKENS = setOf("sessionid")
    private val YT_REQUIRED_TOKENS = setOf("SAPISID", "__Secure-3PSID", "SID", "LOGIN_INFO")
    private val X_REQUIRED_TOKENS = setOf("auth_token")

    fun parseRawCookieHeader(domain: String, rawHeader: String?): List<CapturedCookieEntry> {
        if (rawHeader.isNullOrBlank()) return emptyList()
        val futureExpiry = (System.currentTimeMillis() / 1000L) + 365L * 24L * 3600L
        val normalizedDomain = if (domain.startsWith(".")) domain else ".$domain"
        return rawHeader.split(";").mapNotNull { segment ->
            val trimmed = segment.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val name = trimmed.substring(0, eq).trim()
            val value = trimmed.substring(eq + 1).trim()
            if (name.isEmpty()) return@mapNotNull null
            CapturedCookieEntry(
                domain = normalizedDomain,
                includeSubdomains = true,
                path = "/",
                secure = true,
                expiresEpochSeconds = futureExpiry,
                name = name,
                value = value
            )
        }
    }

    fun hasValidSession(platform: MediaPlatform, entries: List<CapturedCookieEntry>): Boolean {
        val names = entries.filter { it.value.isNotBlank() }.map { it.name }.toSet()
        return when (platform) {
            MediaPlatform.INSTAGRAM -> IG_REQUIRED_TOKENS.any { it in names }
            MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> YT_REQUIRED_TOKENS.any { it in names }
            MediaPlatform.TWITTER -> X_REQUIRED_TOKENS.any { it in names }
        }
    }

    fun hasValidSessionInNetscapeText(platform: MediaPlatform, netscapeText: String): Boolean {
        val names = netscapeText.lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line ->
                val cols = line.split("\t")
                if (cols.size >= 7 && cols[6].isNotBlank()) cols[5] else null
            }
            .toSet()
        return when (platform) {
            MediaPlatform.INSTAGRAM -> IG_REQUIRED_TOKENS.any { it in names }
            MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> YT_REQUIRED_TOKENS.any { it in names }
            MediaPlatform.TWITTER -> X_REQUIRED_TOKENS.any { it in names }
        }
    }

    fun buildNetscapeContent(entries: List<CapturedCookieEntry>): String {
        val deduped = linkedMapOf<Pair<String, String>, CapturedCookieEntry>()
        for (entry in entries) {
            deduped[entry.domain to entry.name] = entry
        }
        val sb = StringBuilder()
        sb.append("# Netscape HTTP Cookie File\n")
        sb.append("# Generated locally by PulseTube (stays strictly on-device)\n\n")
        for (c in deduped.values) {
            val subdomainFlag = if (c.includeSubdomains) "TRUE" else "FALSE"
            val secureFlag = if (c.secure) "TRUE" else "FALSE"
            sb.append(
                "${c.domain}\t$subdomainFlag\t${c.path}\t$secureFlag\t${c.expiresEpochSeconds}\t${c.name}\t${c.value}\n"
            )
        }
        return sb.toString()
    }
}

class CookieVault(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("pulsetube_cookie_vault", Context.MODE_PRIVATE)
    private val cookiesDir = File(appContext.filesDir, "cookies").apply { mkdirs() }

    private val _statuses = MutableStateFlow(buildStatusSnapshot())
    val statuses: StateFlow<Map<MediaPlatform, CookieAccountStatus>> = _statuses.asStateFlow()

    fun getLoginUrlsFor(platform: MediaPlatform): List<String> = when (platform) {
        MediaPlatform.INSTAGRAM -> listOf(
            "https://www.instagram.com/",
            "https://instagram.com/",
            "https://m.instagram.com/"
        )
        MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> listOf(
            "https://www.youtube.com/",
            "https://m.youtube.com/",
            "https://accounts.google.com/",
            "https://google.com/"
        )
        MediaPlatform.TWITTER -> listOf(
            "https://x.com/",
            "https://twitter.com/"
        )
    }

    fun getInitialLoginUrl(platform: MediaPlatform): String = when (platform) {
        MediaPlatform.INSTAGRAM -> "https://www.instagram.com/accounts/login/"
        MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC ->
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F"
        MediaPlatform.TWITTER -> "https://x.com/i/flow/login"
    }

    fun getCookieFile(platform: MediaPlatform): File? {
        val canonical = canonicalPlatform(platform)
        val f = cookieFileFor(canonical)
        return if (f.exists() && f.length() > 20L) f else null
    }

    fun captureFromWebViewCookieManager(platform: MediaPlatform, hintLabel: String? = null): Boolean {
        val canonical = canonicalPlatform(platform)
        val cm = CookieManager.getInstance()
        cm.flush()

        val allEntries = mutableListOf<CapturedCookieEntry>()
        for (url in getLoginUrlsFor(canonical)) {
            val host = runCatching { java.net.URI(url).host }.getOrNull() ?: continue
            val raw = cm.getCookie(url)
            allEntries += CookieFormatter.parseRawCookieHeader(host, raw)
        }

        if (!CookieFormatter.hasValidSession(canonical, allEntries)) {
            return false
        }

        val content = CookieFormatter.buildNetscapeContent(allEntries)
        val file = cookieFileFor(canonical)
        file.writeText(content)
        runCatching { file.setReadable(true, true) }

        val label = hintLabel?.takeIf { it.isNotBlank() } ?: defaultConnectedLabel(canonical, allEntries)
        prefs.edit()
            .putString(keyLabel(canonical), label)
            .putBoolean(keyExpired(canonical), false)
            .putLong(keyUpdated(canonical), System.currentTimeMillis())
            .apply()
        refresh()
        return true
    }

    fun importNetscapeCookies(platform: MediaPlatform, netscapeText: String): Boolean {
        val canonical = canonicalPlatform(platform)
        if (!CookieFormatter.hasValidSessionInNetscapeText(canonical, netscapeText)) {
            return false
        }
        val file = cookieFileFor(canonical)
        file.writeText(netscapeText)
        runCatching { file.setReadable(true, true) }
        prefs.edit()
            .putString(keyLabel(canonical), "Imported cookies.txt")
            .putBoolean(keyExpired(canonical), false)
            .putLong(keyUpdated(canonical), System.currentTimeMillis())
            .apply()
        refresh()
        return true
    }

    fun markSessionExpired(platform: MediaPlatform) {
        val canonical = canonicalPlatform(platform)
        prefs.edit().putBoolean(keyExpired(canonical), true).apply()
        refresh()
    }

    fun clearCookies(platform: MediaPlatform) {
        val canonical = canonicalPlatform(platform)
        cookieFileFor(canonical).delete()
        prefs.edit()
            .remove(keyLabel(canonical))
            .remove(keyExpired(canonical))
            .remove(keyUpdated(canonical))
            .apply()
        // Also clear WebView cookies for a clean next login
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
        refresh()
    }

    private fun refresh() {
        _statuses.value = buildStatusSnapshot()
    }

    private fun buildStatusSnapshot(): Map<MediaPlatform, CookieAccountStatus> {
        return listOf(MediaPlatform.INSTAGRAM, MediaPlatform.YOUTUBE, MediaPlatform.TWITTER)
            .associateWith { p ->
                val f = cookieFileFor(p)
                val connected = f.exists() && f.length() > 20L
                val defaultPrompt = when (p) {
                    MediaPlatform.INSTAGRAM -> "Stories, Highlights & private accounts"
                    MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> "Age-restricted & member clips"
                    MediaPlatform.TWITTER -> "Sensitive & protected posts"
                }
                CookieAccountStatus(
                    platform = p,
                    isConnected = connected,
                    accountLabel = if (connected) {
                        prefs.getString(keyLabel(p), null) ?: "Connected on-device"
                    } else {
                        defaultPrompt
                    },
                    isExpired = connected && prefs.getBoolean(keyExpired(p), false),
                    updatedAtMillis = prefs.getLong(keyUpdated(p), 0L)
                )
            }
    }

    private fun defaultConnectedLabel(platform: MediaPlatform, entries: List<CapturedCookieEntry>): String {
        val dsUser = entries.firstOrNull { it.name == "ds_user" }?.value
        if (!dsUser.isNullOrBlank()) return "@$dsUser"
        return when (platform) {
            MediaPlatform.INSTAGRAM -> "Instagram session saved"
            MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> "YouTube session saved"
            MediaPlatform.TWITTER -> "X session saved"
        }
    }

    private fun canonicalPlatform(platform: MediaPlatform): MediaPlatform =
        if (platform == MediaPlatform.YOUTUBE_MUSIC) MediaPlatform.YOUTUBE else platform

    private fun cookieFileFor(platform: MediaPlatform): File = when (platform) {
        MediaPlatform.INSTAGRAM -> File(cookiesDir, "ig_cookies.txt")
        MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> File(cookiesDir, "yt_cookies.txt")
        MediaPlatform.TWITTER -> File(cookiesDir, "x_cookies.txt")
    }

    private fun keyLabel(p: MediaPlatform) = "label_${p.name}"
    private fun keyExpired(p: MediaPlatform) = "expired_${p.name}"
    private fun keyUpdated(p: MediaPlatform) = "updated_${p.name}"
}
