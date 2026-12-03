package com.chandan.pulsetube.core.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.chandan.pulsetube.core.engine.DirectMediaDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class Downloading(val percent: Int) : AppUpdateState
    data class Ready(val apk: File) : AppUpdateState
    data class Message(val text: String) : AppUpdateState
}

internal class AppUpdater(private val context: Context, client: OkHttpClient) {
    private companion object {
        const val REPOSITORY = "chandan0000001/Video-downloader"
        const val MAX_APK_BYTES = 200L * 1024 * 1024
        val assetName = Regex("""pulsetube-(arm64-v8a|armeabi-v7a|x86_64)-(\d+)\.apk""")
        val sha256Digest = Regex("sha256:[a-fA-F0-9]{64}")
    }

    private val metadataClient = client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
    private val downloader = DirectMediaDownloader(client)
    private val directory = File(context.cacheDir, "app-updates")

    private data class Asset(val abi: String, val version: Long, val url: String, val size: Long, val digest: String?)

    suspend fun checkAndDownload(onProgress: (AppUpdateState.Downloading) -> Unit): AppUpdateState =
        withContext(Dispatchers.IO) {
            val installed = installedPackage()
            val installedCode = PackageInfoCompat.getLongVersionCode(installed)
            val assets = latestAssets() ?: return@withContext AppUpdateState.Message("No app release is available on GitHub yet.")
            val matching = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
                assets.filter { it.abi == abi && it.version > installedCode }.maxByOrNull { it.version }
            }
            if (matching == null) {
                val text = if (assets.none { it.abi in Build.SUPPORTED_ABIS }) {
                    "This release has no APK for your device."
                } else {
                    "PulseTube is up to date."
                }
                return@withContext AppUpdateState.Message(text)
            }

            check(directory.isDirectory || directory.mkdirs()) { "Could not create the update directory." }
            val apk = File(directory, "pulsetube-${matching.version}.apk")
            if (apk.length() == matching.size && isVerified(apk, installed, matching)) {
                return@withContext AppUpdateState.Ready(apk)
            }
            directory.listFiles()?.forEach { it.delete() }
            val temporary = File(directory, "update.part")
            try {
                onProgress(AppUpdateState.Downloading(0))
                var lastPercent = 0
                downloader.download(matching.url, temporary, allowParallel = false) { bytes, _ ->
                    val percent = (100.0 * bytes / matching.size).toInt().coerceIn(0, 99)
                    if (percent > lastPercent) {
                        lastPercent = percent
                        onProgress(AppUpdateState.Downloading(percent))
                    }
                }
                check(temporary.length() == matching.size && temporary.renameTo(apk)) {
                    "The APK download was incomplete."
                }
                if (!isVerified(apk, installed, matching)) {
                    apk.delete()
                    error("The release APK does not match this app's package, version, or signing certificate.")
                }
                AppUpdateState.Ready(apk)
            } finally {
                temporary.delete()
            }
        }

    fun installIntent(apk: File): Intent {
        check(apk.isFile) { "The downloaded update is no longer available. Check again." }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun latestAssets(): List<Asset>? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPOSITORY/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "PulseTube-Android")
            .build()
        return metadataClient.newCall(request).execute().use { response ->
            when (response.code) {
                404 -> return null
                403, 429 -> error("GitHub is limiting update checks. Try again later.")
            }
            check(response.isSuccessful) { "GitHub returned HTTP ${response.code}." }
            val release = Json.parseToJsonElement(response.body?.string().orEmpty()) as? JsonObject
                ?: error("GitHub returned invalid release information.")
            (release["assets"] as? JsonArray).orEmpty().mapNotNull { item ->
                val entry = item as? JsonObject ?: return@mapNotNull null
                val name = entry["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val match = assetName.matchEntire(name) ?: return@mapNotNull null
                val version = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                val size = entry["size"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                if (size !in 1..MAX_APK_BYTES) return@mapNotNull null
                val url = entry["browser_download_url"]?.jsonPrimitive?.contentOrNull?.toHttpUrlOrNull()
                    ?: return@mapNotNull null
                if (url.scheme != "https" || url.host != "github.com" ||
                    !url.encodedPath.startsWith("/$REPOSITORY/releases/download/") || url.pathSegments.last() != name
                ) return@mapNotNull null
                val digest = entry["digest"]?.jsonPrimitive?.contentOrNull?.takeIf(sha256Digest::matches)
                Asset(match.groupValues[1], version, url.toString(), size, digest)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun installedPackage(): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, signingFlags())

    @Suppress("DEPRECATION")
    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<Signature> =
        if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners.orEmpty().toSet()
        else info.signatures.orEmpty().toSet()

    @Suppress("DEPRECATION")
    private fun isVerified(apk: File, installed: PackageInfo, asset: Asset): Boolean {
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags()) ?: return false
        val signatures = signers(installed)
        if (info.packageName != context.packageName || PackageInfoCompat.getLongVersionCode(info) != asset.version ||
            signatures.isEmpty() || signatures != signers(info)
        ) return false
        val expected = asset.digest?.substringAfter(':') ?: return true
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expected, ignoreCase = true)
    }
}
