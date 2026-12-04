package com.pulsetube.core.engine

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/** Extracts only the bundled C++ runtime needed by the legacy FFmpeg process, independent of Python startup. */
internal object LegacyRuntimeDependencies {
    private val webpLibraries = listOf("libsharpyuv.so", "libwebp.so", "libwebpdecoder.so", "libwebpdemux.so", "libwebpmux.so")
    private val dependencyNames = setOf(
        "libc++_shared.so",
        "libcrypto.so.3",
        "libexpat.so.1",
        "libandroid-support.so",
        "libandroid-posix-semaphore.so"
    )

    @Synchronized
    fun ensure(context: Context, ffmpegLibraryDirectory: File) {
        val archive = File(context.applicationInfo.nativeLibraryDir, "libpython.zip.so")
        if (!archive.isFile) {
            throw EngineFailure(
                MediaEngineId.LEGACY_FFMPEG,
                "resolve_native_dependencies",
                EngineErrorCategory.NATIVE_LOAD,
                UnsatisfiedLinkError("Bundled C++ runtime archive is missing")
            )
        }
        try {
            check(ffmpegLibraryDirectory.mkdirs() || ffmpegLibraryDirectory.isDirectory)
            ZipFile(archive).use { zip ->
                for (name in dependencyNames) {
                    val destination = File(ffmpegLibraryDirectory, name)
                    if (destination.isFile && destination.length() > 1024L) continue
                    val entry = zip.getEntry("usr/lib/$name") ?: continue
                    val temporary = File(ffmpegLibraryDirectory, "$name.tmp")
                    val content = zip.getInputStream(entry).use { it.readBytes() }
                    // PyPI-style native runtime archives encode Unix symlinks as their target path.
                    val target = content.toString(Charsets.UTF_8).takeIf { content.size < 256 && it.startsWith("lib") }
                    val bytes = target?.let { zip.getEntry("usr/lib/$it") }
                        ?.let { targetEntry -> zip.getInputStream(targetEntry).use { it.readBytes() } }
                        ?: content
                    FileOutputStream(temporary).use { it.write(bytes) }
                    if (temporary.length() <= 1024L || !temporary.renameTo(destination)) {
                        temporary.delete()
                        throw UnsatisfiedLinkError("A bundled native dependency could not be extracted")
                    }
                }
            }
            val nativeDirectory = File(context.applicationInfo.nativeLibraryDir)
            val staged = webpLibraries.map { name -> File(ffmpegLibraryDirectory, name) }
            val marker = File(ffmpegLibraryDirectory, ".pulse-webp-1.6.0")
            if (!marker.isFile || staged.any { !it.isFile || it.length() <= 1024L }) {
                val replacements = webpLibraries.map { name -> name to File(nativeDirectory, name) }
                if (replacements.all { (_, source) -> source.isFile && source.length() > 1024L }) {
                    for ((name, source) in replacements) {
                        val destination = File(ffmpegLibraryDirectory, name)
                        val temporary = File(ffmpegLibraryDirectory, "$name.pulse-tmp")
                        source.copyTo(temporary, overwrite = true)
                        if (temporary.length() <= 1024L || !temporary.renameTo(destination)) {
                            temporary.delete()
                            throw UnsatisfiedLinkError("A 16 KB compatible WebP dependency could not be staged")
                        }
                    }
                    marker.writeText("libwebp 1.6.0\n")
                }
            }
        } catch (failure: EngineFailure) {
            throw failure
        } catch (error: Exception) {
            throw EngineFailure(
                MediaEngineId.LEGACY_FFMPEG,
                "resolve_native_dependencies",
                EngineErrorCategory.NATIVE_LOAD,
                error
            )
        }
    }
}
