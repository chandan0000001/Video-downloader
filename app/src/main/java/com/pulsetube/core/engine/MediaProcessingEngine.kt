package com.pulsetube.core.engine

import android.content.Context
import java.io.File

interface MediaProcessingEngine {
    suspend fun mergeVideoAndAudio(context: Context, video: File, audio: File, output: File): File
    suspend fun convertAudio(
        context: Context,
        input: File,
        cover: File?,
        output: File,
        codec: com.pulsetube.core.model.AudioCodecFormat,
        bitrateKbps: Int
    ): File
}

/** Selects an on-device operation deterministically, falling back only for processing capability failures. */
object MediaProcessingRouter {
    suspend fun mergeVideoAndAudio(context: Context, video: File, audio: File, output: File): File {
        try {
            EngineDiagnostics.begin(context, MediaEngineId.ANDROID_MEDIA, "stream_copy_mux")
            val result = AndroidTrackMuxer.mergeVideoAndAudio(context, video, audio, output)
            EngineDiagnostics.success(context, MediaEngineId.ANDROID_MEDIA, "stream_copy_mux")
            return result
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            EngineDiagnostics.report(context, MediaEngineId.ANDROID_MEDIA, "stream_copy_mux", EngineState.FAILED, EngineErrorCategory.CANCELLED)
            throw cancelled
        } catch (failure: EngineFailure) {
            EngineDiagnostics.failure(context, MediaEngineId.ANDROID_MEDIA, "stream_copy_mux", failure)
            if (failure.category !in setOf(EngineErrorCategory.UNSUPPORTED_FORMAT, EngineErrorCategory.INTERNAL, EngineErrorCategory.NATIVE_LOAD)) {
                throw failure
            }
        }
        try {
            (context.applicationContext as? com.pulsetube.PulseTubeApp)?.awaitNativeMediaReady()
            EngineDiagnostics.begin(context, MediaEngineId.NATIVE_MEDIA, "packet_copy_mux")
            val result = NativeMediaBridge.mergeVideoAndAudio(context, video, audio, output)
            EngineDiagnostics.success(context, MediaEngineId.NATIVE_MEDIA, "packet_copy_mux")
            return result
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            EngineDiagnostics.report(context, MediaEngineId.NATIVE_MEDIA, "packet_copy_mux", EngineState.FAILED, EngineErrorCategory.CANCELLED)
            throw cancelled
        } catch (failure: EngineFailure) {
            EngineDiagnostics.failure(context, MediaEngineId.NATIVE_MEDIA, "packet_copy_mux", failure)
            if (failure.category !in setOf(EngineErrorCategory.UNSUPPORTED_FORMAT, EngineErrorCategory.NATIVE_LOAD)) throw failure
        }
        (context.applicationContext as? com.pulsetube.PulseTubeApp)?.awaitLegacyFfmpegReady()
        return LegacyFfmpegEngine.mergeVideoAndAudio(context, video, audio, output)
    }

    suspend fun convertAudio(
        context: Context,
        input: File,
        cover: File?,
        output: File,
        codec: com.pulsetube.core.model.AudioCodecFormat,
        bitrateKbps: Int
    ): File = LegacyFfmpegEngine.convertAudio(context, input, cover, output, codec, bitrateKbps)
}

object LegacyFfmpegEngine : MediaProcessingEngine {
    override suspend fun mergeVideoAndAudio(context: Context, video: File, audio: File, output: File): File {
        EngineDiagnostics.begin(context, MediaEngineId.LEGACY_FFMPEG, "merge_fallback")
        return try {
            NativeFfmpegRunner.mergeVideoAndAudio(context, video, audio, output)
            EngineDiagnostics.success(context, MediaEngineId.LEGACY_FFMPEG, "merge_fallback")
            output
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            EngineDiagnostics.report(context, MediaEngineId.LEGACY_FFMPEG, "merge_fallback", EngineState.FAILED, EngineErrorCategory.CANCELLED)
            throw cancelled
        } catch (error: Exception) {
            EngineDiagnostics.failure(context, MediaEngineId.LEGACY_FFMPEG, "merge_fallback", error)
            throw EngineFailure(MediaEngineId.LEGACY_FFMPEG, "merge_fallback", EngineDiagnostics.classify(error), error)
        }
    }

    override suspend fun convertAudio(
        context: Context,
        input: File,
        cover: File?,
        output: File,
        codec: com.pulsetube.core.model.AudioCodecFormat,
        bitrateKbps: Int
    ): File {
        EngineDiagnostics.begin(context, MediaEngineId.LEGACY_FFMPEG, "audio_conversion")
        return try {
            NativeFfmpegRunner.convertAudio(context, input, cover, output, codec, bitrateKbps)
            EngineDiagnostics.success(context, MediaEngineId.LEGACY_FFMPEG, "audio_conversion")
            output
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            EngineDiagnostics.report(context, MediaEngineId.LEGACY_FFMPEG, "audio_conversion", EngineState.FAILED, EngineErrorCategory.CANCELLED)
            throw cancelled
        } catch (error: Exception) {
            EngineDiagnostics.failure(context, MediaEngineId.LEGACY_FFMPEG, "audio_conversion", error)
            throw EngineFailure(MediaEngineId.LEGACY_FFMPEG, "audio_conversion", EngineDiagnostics.classify(error), error)
        }
    }
}
