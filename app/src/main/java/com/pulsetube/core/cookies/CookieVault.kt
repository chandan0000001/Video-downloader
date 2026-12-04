package com.pulsetube.core.cookies

import android.content.Context
import android.webkit.CookieManager
import com.pulsetube.core.model.CookieAccountStatus
import com.pulsetube.core.model.MediaPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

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

    private companion object {
        const val KEY_ALIAS = "com.pulsetube.cookie-vault.aes-gcm.v1"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val FILE_MAGIC = byteArrayOf(0x50, 0x54, 0x43, 0x56, 0x01) // PTCV + version
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("pulsetube_cookie_vault", Context.MODE_PRIVATE)
    private val cookiesDir = File(appContext.filesDir, "cookies").apply { mkdirs() }
    private val runtimeCookiesDir = File(appContext.cacheDir, "cookie-runtime")

    private val _statuses = MutableStateFlow(buildStatusSnapshot())
    val statuses: StateFlow<Map<MediaPlatform, CookieAccountStatus>> = _statuses.asStateFlow()

    init {
        // Remove plaintext leases left behind if Android killed PulseTube during yt-dlp.
        runtimeCookiesDir.listFiles()?.forEach { it.delete() }
        migrateLegacyCookieFiles()
        refresh()
    }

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

    fun hasCookies(platform: MediaPlatform): Boolean {
        val canonical = canonicalPlatform(platform)
        val encrypted = cookieFileFor(canonical)
        val legacy = legacyCookieFileFor(canonical)
        return (encrypted.exists() && encrypted.length() > FILE_MAGIC.size + IV_BYTES + 16) ||
            (legacy.exists() && legacy.length() > 20L)
    }

    /** Decrypts only for the lifetime of a local yt-dlp operation; no plaintext jar is kept at rest. */
    suspend fun <T> withCookieFile(
        platform: MediaPlatform,
        enabled: Boolean = true,
        block: suspend (File?) -> T
    ): T {
        if (!enabled) return block(null)
        val canonical = canonicalPlatform(platform)
        val tempFile = withContext(Dispatchers.IO) {
            migrateLegacyCookieFiles()
            val encrypted = cookieFileFor(canonical)
            val plaintext = when {
                encrypted.isFile -> decrypt(encrypted.readBytes())
                legacyCookieFileFor(canonical).isFile -> legacyCookieFileFor(canonical).readBytes()
                else -> return@withContext null
            }
            check(runtimeCookiesDir.isDirectory || runtimeCookiesDir.mkdirs()) { "Cannot create private cookie runtime directory." }
            File(runtimeCookiesDir, "${canonical.name.lowercase()}-${UUID.randomUUID()}.txt").also { file ->
                FileOutputStream(file).use { output ->
                    output.write(plaintext)
                    output.fd.sync()
                }
                check(file.setReadable(true, true)) { "Cannot restrict temporary cookie file permissions." }
                file.setWritable(false, true)
            }
        }
        return try {
            block(tempFile)
        } finally {
            withContext(Dispatchers.IO) { tempFile?.delete() }
        }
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
        writeEncrypted(cookieFileFor(canonical), content.toByteArray(Charsets.UTF_8))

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
        writeEncrypted(cookieFileFor(canonical), netscapeText.toByteArray(Charsets.UTF_8))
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
        File(cookiesDir, cookieFileFor(canonical).name + ".new").delete()
        legacyCookieFileFor(canonical).delete()
        runtimeCookiesDir.listFiles()?.filter { it.name.startsWith(canonical.name.lowercase() + "-") }?.forEach { it.delete() }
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
                val connected = hasCookies(p)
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
        MediaPlatform.INSTAGRAM -> File(cookiesDir, "ig_cookies.enc")
        MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> File(cookiesDir, "yt_cookies.enc")
        MediaPlatform.TWITTER -> File(cookiesDir, "x_cookies.enc")
    }

    private fun legacyCookieFileFor(platform: MediaPlatform): File = when (platform) {
        MediaPlatform.INSTAGRAM -> File(cookiesDir, "ig_cookies.txt")
        MediaPlatform.YOUTUBE, MediaPlatform.YOUTUBE_MUSIC -> File(cookiesDir, "yt_cookies.txt")
        MediaPlatform.TWITTER -> File(cookiesDir, "x_cookies.txt")
    }

    @Synchronized
    private fun migrateLegacyCookieFiles() {
        for (platform in listOf(MediaPlatform.INSTAGRAM, MediaPlatform.YOUTUBE, MediaPlatform.TWITTER)) {
            val legacy = legacyCookieFileFor(platform)
            if (!legacy.isFile) continue
            val encrypted = cookieFileFor(platform)
            try {
                if (!encrypted.isFile) writeEncrypted(encrypted, legacy.readBytes())
                legacy.delete()
            } catch (_: Exception) {
                // Keep the existing session intact if migration cannot complete; retry next launch.
            }
        }
    }

    @Synchronized
    private fun writeEncrypted(destination: File, plaintext: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plaintext)
        val payload = ByteArrayOutputStream(FILE_MAGIC.size + cipher.iv.size + encrypted.size).apply {
            write(FILE_MAGIC)
            write(cipher.iv)
            write(encrypted)
        }.toByteArray()
        val staging = File(cookiesDir, destination.name + ".new")
        try {
            FileOutputStream(staging).use { output ->
                output.write(payload)
                output.fd.sync()
            }
            check(staging.setReadable(true, true)) { "Cannot restrict encrypted cookie file permissions." }
            check(staging.renameTo(destination)) { "Cannot atomically save encrypted cookies." }
        } finally {
            staging.delete()
        }
    }

    @Synchronized
    private fun decrypt(payload: ByteArray): ByteArray {
        require(payload.size > FILE_MAGIC.size + IV_BYTES + 16 &&
            payload.copyOfRange(0, FILE_MAGIC.size).contentEquals(FILE_MAGIC)) {
            "Stored cookie data is not a supported encrypted file."
        }
        val ivStart = FILE_MAGIC.size
        val iv = payload.copyOfRange(ivStart, ivStart + IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(payload, ivStart + IV_BYTES, payload.size - ivStart - IV_BYTES)
    }

    @Synchronized
    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun keyLabel(p: MediaPlatform) = "label_${p.name}"
    private fun keyExpired(p: MediaPlatform) = "expired_${p.name}"
    private fun keyUpdated(p: MediaPlatform) = "updated_${p.name}"
}
