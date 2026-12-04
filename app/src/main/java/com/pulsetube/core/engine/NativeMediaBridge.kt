package com.pulsetube.core.engine

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Narrow JNI surface for packet-copy operations. It never accepts arbitrary command arguments. */
object NativeMediaBridge : MediaProcessingEngine {
    @Volatile private var loaded = false
    private val worker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "PulseNativeMedia").apply { isDaemon = true } }
    @Synchronized fun initialize() {
        if (!loaded) { System.loadLibrary("pulsemedia"); loaded = true }
    }
    private external fun nativeMerge(video: String, audio: String, output: String, cancellation: AtomicBoolean): Int

    override suspend fun mergeVideoAndAudio(context: Context, video: File, audio: File, output: File): File =
        suspendCancellableCoroutine { continuation ->
            if (!video.isFile || !audio.isFile) throw EngineFailure(MediaEngineId.NATIVE_MEDIA, "validate_input", EngineErrorCategory.INVALID_INPUT, IllegalArgumentException("Input is absent"))
            val cancellation = AtomicBoolean(false)
            val settled = AtomicBoolean(false)
            continuation.invokeOnCancellation { cancellation.set(true); settled.set(true) }
            worker.execute {
                if (!continuation.isActive) return@execute
                try {
                    initialize()
                    val parent = output.parentFile
                    if (parent != null && ((!parent.exists() && !parent.mkdirs()) || !parent.isDirectory || !parent.canWrite())) throw EngineFailure(MediaEngineId.NATIVE_MEDIA, "prepare_output", EngineErrorCategory.STORAGE, java.io.IOException("Output directory is unavailable"))
                    output.delete()
                    val result = nativeMerge(video.absolutePath, audio.absolutePath, output.absolutePath, cancellation)
                    if (cancellation.get()) throw kotlinx.coroutines.CancellationException("Native media operation cancelled")
                    if (result < 0) {
                        output.delete()
                        val category = when (result) {
                            -12 -> EngineErrorCategory.INTERNAL
                            -2, -1094995529, -1381258232 -> EngineErrorCategory.INVALID_INPUT
                            -22, -1414092869, -1481985528 -> EngineErrorCategory.UNSUPPORTED_FORMAT
                            -13, -28 -> EngineErrorCategory.STORAGE
                            else -> EngineErrorCategory.INTERNAL
                        }
                        throw EngineFailure(MediaEngineId.NATIVE_MEDIA, "packet_copy_mux", category, IllegalStateException("Native media operation failed ($result)"))
                    }
                    val expectedVideo = MediaCapabilityDetector.readTrack(video, audio = false).mime
                    val expectedAudio = MediaCapabilityDetector.readTrack(audio, audio = true).mime
                    MediaOutputValidator.validate(output, expectedVideo, expectedAudio)
                    if (settled.compareAndSet(false, true)) continuation.resume(output) { _, _, _ -> output.delete() }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    output.delete()
                    if (settled.compareAndSet(false, true)) continuation.resumeWith(Result.failure(cancelled))
                } catch (failure: EngineFailure) {
                    output.delete()
                    if (settled.compareAndSet(false, true)) continuation.resumeWith(Result.failure(failure))
                } catch (error: UnsatisfiedLinkError) {
                    output.delete()
                    val failure = EngineFailure(MediaEngineId.NATIVE_MEDIA, "load", EngineErrorCategory.NATIVE_LOAD, error)
                    if (settled.compareAndSet(false, true)) continuation.resumeWith(Result.failure(failure))
                } catch (error: Exception) {
                    output.delete()
                    val failure = EngineFailure(MediaEngineId.NATIVE_MEDIA, "packet_copy_mux", EngineDiagnostics.classify(error), error)
                    if (settled.compareAndSet(false, true)) continuation.resumeWith(Result.failure(failure))
                }
            }
        }

    override suspend fun convertAudio(context: Context, input: File, cover: File?, output: File, codec: com.pulsetube.core.model.AudioCodecFormat, bitrateKbps: Int): File =
        throw EngineFailure(MediaEngineId.NATIVE_MEDIA, "audio_conversion", EngineErrorCategory.UNSUPPORTED_FORMAT, UnsupportedOperationException("Native conversion is not enabled yet"))
}
