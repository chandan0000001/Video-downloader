package com.chandan.pulsetube.core.storage

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import com.chandan.pulsetube.core.url.MediaUrlValidator
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class SavedMediaResult(
    val contentUri: Uri,
    val folderLabel: String,
    val sizeBytes: Long,
    val mimeType: String
)

object MediaStoreSaver {

    fun detectMimeType(file: File): String = when (file.extension.lowercase()) {
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "gif" -> "image/gif"
        else -> "application/octet-stream"
    }

    suspend fun saveFileToDeviceStorage(
        context: Context,
        sourceFile: File,
        desiredTitle: String,
        subfolder: String = "PulseTube",
        treeUriString: String? = null,
        treeLabel: String? = null
    ): SavedMediaResult {
        val mime = detectMimeType(sourceFile)
        val safeBase = MediaUrlValidator.sanitizeFilename(desiredTitle)
        val ext = sourceFile.extension.lowercase().ifEmpty { "mp4" }
        val fileName = "$safeBase.$ext"

        if (treeUriString != null) {
            return saveToChosenFolder(context, sourceFile, fileName, mime, treeUriString, treeLabel)
        }

        val isAudio = mime.startsWith("audio/")
        val isImage = mime.startsWith("image/")

        val basePublicDir = when {
            isAudio -> Environment.DIRECTORY_MUSIC
            isImage -> Environment.DIRECTORY_PICTURES
            else -> Environment.DIRECTORY_MOVIES
        }
        val relativePath = "$basePublicDir/$subfolder"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val collection = when {
                isAudio -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                isImage -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val itemUri = resolver.insert(collection, values)
                ?: throw IllegalStateException("MediaStore failed to allocate output file")

            try {
                resolver.openOutputStream(itemUri)?.use { copyMedia(sourceFile, it) }
                    ?: error("Unable to open MediaStore output stream")
                currentCoroutineContext().ensureActive()

                val doneValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(itemUri, doneValues, null, null)
                return SavedMediaResult(
                    contentUri = itemUri,
                    folderLabel = "Saved to $relativePath",
                    sizeBytes = sourceFile.length(),
                    mimeType = mime
                )
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val targetDir = File(Environment.getExternalStoragePublicDirectory(basePublicDir), subfolder).apply {
                mkdirs()
            }
            val destFile = createUniqueFile(targetDir, safeBase, ext)
            try {
                destFile.outputStream().use { copyMedia(sourceFile, it) }
            } catch (e: Exception) {
                destFile.delete()
                throw e
            }
            MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mime), null)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
            return SavedMediaResult(
                contentUri = uri,
                folderLabel = "Saved to $relativePath",
                sizeBytes = destFile.length(),
                mimeType = mime
            )
        }
    }

    private suspend fun saveToChosenFolder(
        context: Context,
        source: File,
        fileName: String,
        mime: String,
        treeUriString: String,
        folderLabel: String?
    ): SavedMediaResult {
        val tree = Uri.parse(treeUriString)
        val resolver = context.contentResolver
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val item = try {
            DocumentsContract.createDocument(resolver, root, mime, fileName)
        } catch (e: SecurityException) {
            throw IllegalStateException("Folder access was lost. Choose the download folder again in Settings.", e)
        } ?: error("Could not create a file in the selected folder. Check its permissions and free space.")

        try {
            resolver.openOutputStream(item, "w")?.use { copyMedia(source, it) }
                ?: error("Android could not open the file in the selected folder.")
            currentCoroutineContext().ensureActive()
            return SavedMediaResult(item, "Saved to ${folderLabel ?: "selected folder"}", source.length(), mime)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, item) }
            throw e
        }
    }

    private suspend fun copyMedia(source: File, output: OutputStream) {
        val job = currentCoroutineContext()
        val buffer = ByteArray(128 * 1024)
        source.inputStream().use { input ->
            while (true) {
                job.ensureActive()
                val count = input.read(buffer)
                if (count == -1) break
                output.write(buffer, 0, count)
            }
        }
    }

    private fun createUniqueFile(dir: File, base: String, ext: String): File {
        var candidate = File(dir, "$base.$ext")
        var idx = 1
        while (!candidate.createNewFile()) {
            candidate = File(dir, "${base}_$idx.$ext")
            idx++
        }
        return candidate
    }

    fun doesMediaExist(context: Context, uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        return runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    fun deleteMediaFromDevice(context: Context, uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        return runCatching {
            val uri = Uri.parse(uriString)
            if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
        }.getOrDefault(false)
    }

    fun openMedia(context: Context, uriString: String, mimeHint: String): String? {
        if (!doesMediaExist(context, uriString)) {
            return "File was removed or moved from device storage."
        }
        val uri = Uri.parse(uriString)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeHint)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(viewIntent, "Play with").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val startedChooser = runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
        if (startedChooser) return null

        val startedDirect = runCatching {
            context.startActivity(viewIntent)
            true
        }.getOrDefault(false)
        return if (startedDirect) null else "No compatible player app found for $mimeHint."
    }

    fun shareMedia(context: Context, uriString: String, mimeHint: String, title: String): Boolean {
        val uri = Uri.parse(uriString)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeHint
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share / Upload via").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun shareMultipleMedia(
        context: Context,
        uriStrings: List<String>,
        hasVideo: Boolean,
        hasImage: Boolean,
        title: String
    ): Boolean {
        if (uriStrings.isEmpty()) return false
        if (uriStrings.size == 1) {
            val mime = if (hasVideo) "video/mp4" else "image/*"
            return shareMedia(context, uriStrings.first(), mime, title)
        }
        val uris = ArrayList<Uri>(uriStrings.map { Uri.parse(it) })
        val mime = when {
            hasVideo && hasImage -> "*/*"
            hasVideo -> "video/*"
            else -> "image/*"
        }
        val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_TEXT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share ${uris.size} items via").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}
