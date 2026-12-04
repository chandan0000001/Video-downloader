package com.pulsetube.core.engine

import android.content.Context
import android.util.Log
import com.pulsetube.core.model.AudioCodecFormat
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

object NativeFfmpegRunner {

    private fun buildFfmpegCommand(context: Context, args: List<String>): ProcessBuilder {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val ffmpegBin = File(nativeDir, "libffmpeg.so")
        require(ffmpegBin.exists()) { "Native FFmpeg binary not found in $nativeDir" }

        val packagesDir = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val ffmpegLib = File(packagesDir, "ffmpeg/usr/lib").absolutePath
        val pythonLib = File(packagesDir, "python/usr/lib").absolutePath
        LegacyRuntimeDependencies.ensure(context, File(ffmpegLib))
        val ldPath = "$nativeDir:$ffmpegLib:$pythonLib"

        return ProcessBuilder(listOf(ffmpegBin.absolutePath) + args).apply {
            environment()["LD_LIBRARY_PATH"] = ldPath
            redirectErrorStream(true)
        }
    }

    suspend fun mergeVideoAndAudio(
        context: Context,
        videoFile: File,
        audioFile: File,
        outputMp4: File
    ) {
        val startMs = System.currentTimeMillis()
        // Zero-reencode stream copy (with -strict -2 for Opus in MP4); completes in ~0.5-1.5s
        val fastArgs = listOf(
            "-y", "-nostdin", "-loglevel", "error",
            "-threads", "4",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-map", "0:v:0", "-map", "1:a:0",
            "-c:v", "copy",
            "-c:a", "copy",
            "-strict", "-2",
            outputMp4.absolutePath
        )
        val exit1 = runProcess(buildFfmpegCommand(context, fastArgs))
        if (exit1 == 0 && outputMp4.exists() && outputMp4.length() > 0L) {
            Log.i("NativeFfmpegRunner", "Fast copy mux finished in ${System.currentTimeMillis() - startMs}ms")
            return
        }

        outputMp4.delete()
        val compatArgs = listOf(
            "-y", "-nostdin", "-loglevel", "error",
            "-threads", "4",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-map", "0:v:0", "-map", "1:a:0",
            "-c:v", "copy",
            "-c:a", "aac",
            "-b:a", "192k",
            outputMp4.absolutePath
        )
        val exit2 = runProcess(buildFfmpegCommand(context, compatArgs))
        if (exit2 != 0 || !outputMp4.exists() || outputMp4.length() <= 0L) {
            throw IllegalStateException("FFmpeg merge failed (exit=$exit2)")
        }
        Log.i("NativeFfmpegRunner", "Compat AAC mux finished in ${System.currentTimeMillis() - startMs}ms")
    }

    suspend fun convertAudio(
        context: Context,
        inputAudio: File,
        coverImage: File?,
        outputFile: File,
        codec: AudioCodecFormat,
        bitrateKbps: Int
    ) {
        val startMs = System.currentTimeMillis()
        val args = mutableListOf("-y", "-nostdin", "-loglevel", "error", "-threads", "4", "-i", inputAudio.absolutePath)
        val useCover = coverImage != null && coverImage.exists() && codec != AudioCodecFormat.WAV
        if (useCover) {
            args += listOf("-i", coverImage!!.absolutePath)
        }
        args += listOf("-map", "0:a:0")
        if (useCover) {
            args += listOf("-map", "1:v:0", "-disposition:v:0", "attached_pic")
        }

        when (codec) {
            AudioCodecFormat.MP3 -> {
                args += listOf("-c:a", "libmp3lame", "-b:a", "${bitrateKbps}k", "-id3v2_version", "3")
                if (useCover) args += listOf("-c:v", "mjpeg")
            }
            AudioCodecFormat.M4A -> {
                args += listOf("-c:a", "aac", "-b:a", "${bitrateKbps}k", "-movflags", "+faststart")
                if (useCover) args += listOf("-c:v", "mjpeg")
            }
            AudioCodecFormat.WAV -> {
                args += listOf("-c:a", "pcm_s16le")
            }
        }
        args += outputFile.absolutePath

        val exit = runProcess(buildFfmpegCommand(context, args))
        if (exit != 0 && useCover) {
            convertAudio(context, inputAudio, null, outputFile, codec, bitrateKbps)
            return
        }
        if (exit != 0 || !outputFile.exists() || outputFile.length() <= 0L) {
            throw IllegalStateException("FFmpeg audio conversion failed (exit=$exit)")
        }
        Log.i("NativeFfmpegRunner", "Audio conversion (${codec.label}) finished in ${System.currentTimeMillis() - startMs}ms")
    }

    private suspend fun runProcess(pb: ProcessBuilder): Int = coroutineScope {
        val proc = pb.start()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                proc.destroy()
            }
        }
        try {
            proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { /* drain without retaining paths or media metadata */ } }
            val code = proc.waitFor()
            if (code != 0) Log.w("NativeFfmpegRunner", "FFmpeg exited with code=$code")
            code
        } finally {
            watcher.cancel()
        }
    }
}
