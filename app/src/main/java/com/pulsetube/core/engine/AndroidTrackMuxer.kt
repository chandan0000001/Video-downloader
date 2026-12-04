package com.pulsetube.core.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import kotlinx.coroutines.ensureActive

object MediaCapabilityDetector {
    data class Track(val source: File, val index: Int, val format: MediaFormat, val mime: String)

    fun readTrack(file: File, audio: Boolean): Track {
        if (!file.isFile || file.length() <= 0L) {
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "inspect_input", EngineErrorCategory.INVALID_INPUT, IllegalArgumentException("Input file is absent or empty"))
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT) ?: continue
                if (mime.startsWith(if (audio) "audio/" else "video/")) return Track(file, index, format, mime)
            }
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "inspect_input", EngineErrorCategory.INVALID_INPUT, IllegalArgumentException("Required media track is absent"))
        } catch (failure: EngineFailure) {
            throw failure
        } catch (error: SecurityException) {
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "inspect_input", EngineErrorCategory.STORAGE, error)
        } catch (error: UnsupportedOperationException) {
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "inspect_input", EngineErrorCategory.UNSUPPORTED_FORMAT, error)
        } catch (error: Exception) {
            val category = if (error is IllegalArgumentException || error is IllegalStateException || error is java.io.IOException) {
                EngineErrorCategory.INVALID_INPUT
            } else EngineErrorCategory.UNSUPPORTED_FORMAT
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "inspect_input", category, error)
        } finally {
            extractor.release()
        }
    }

    fun outputFormat(videoMime: String, audioMime: String): Pair<Int, String> {
        val mp4Video = setOf("video/avc", "video/hevc", "video/av01", "video/mp4v-es")
        if (videoMime in mp4Video && audioMime == "audio/mp4a-latm") return MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to "mp4"

        if (Build.VERSION.SDK_INT >= 21) {
            val webmVideo = setOf("video/vp8", "video/x-vnd.on2.vp8", "video/vp9", "video/x-vnd.on2.vp9", "video/av01")
            val webmAudio = setOf("audio/opus", "audio/vorbis")
            if (videoMime in webmVideo && audioMime in webmAudio) return MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to "webm"
        }
        throw EngineFailure(
            MediaEngineId.ANDROID_MEDIA,
            "select_container",
            EngineErrorCategory.UNSUPPORTED_FORMAT,
            UnsupportedOperationException("Track codecs do not match a supported Android muxer profile")
        )
    }
}

object AndroidTrackMuxer : MediaProcessingEngine {
    private const val DEFAULT_SAMPLE_CAPACITY = 8 * 1024 * 1024
    private const val MAX_SAMPLE_CAPACITY = 64 * 1024 * 1024

    private data class Cursor(val extractor: MediaExtractor, val trackIndex: Int, val outputTrack: Int, val buffer: ByteBuffer) {
        var size: Int = -1
        var timeUs: Long = -1L
        var flags: Int = 0

        fun load() {
            buffer.clear()
            size = extractor.readSampleData(buffer, 0)
            timeUs = if (size >= 0) extractor.sampleTime else -1L
            flags = if (size >= 0) extractor.sampleFlags else 0
        }
    }

    override suspend fun mergeVideoAndAudio(context: android.content.Context, video: File, audio: File, output: File): File =
        merge(video, audio, output)

    override suspend fun convertAudio(
        context: android.content.Context,
        input: File,
        cover: File?,
        output: File,
        codec: com.pulsetube.core.model.AudioCodecFormat,
        bitrateKbps: Int
    ): File = throw EngineFailure(
        MediaEngineId.ANDROID_MEDIA,
        "audio_conversion",
        EngineErrorCategory.UNSUPPORTED_FORMAT,
        UnsupportedOperationException("Platform audio conversion is not selected for this output format")
    )

    private suspend fun merge(videoFile: File, audioFile: File, requestedOutput: File): File {
        val videoTrack = MediaCapabilityDetector.readTrack(videoFile, audio = false)
        val audioTrack = MediaCapabilityDetector.readTrack(audioFile, audio = true)
        val (format, extension) = MediaCapabilityDetector.outputFormat(videoTrack.mime, audioTrack.mime)
        val output = File(requestedOutput.parentFile, requestedOutput.nameWithoutExtension + "." + extension)
        output.delete()

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            videoExtractor.selectTrack(videoTrack.index)
            audioExtractor.selectTrack(audioTrack.index)
            muxer = MediaMuxer(output.absolutePath, format)
            val outVideo = muxer.addTrack(videoTrack.format)
            val outAudio = muxer.addTrack(audioTrack.format)
            muxer.start()

            val video = Cursor(videoExtractor, videoTrack.index, outVideo, sampleBuffer(videoTrack.format))
            val audio = Cursor(audioExtractor, audioTrack.index, outAudio, sampleBuffer(audioTrack.format))
            video.load()
            audio.load()
            val info = MediaCodecBufferInfoFactory.create()
            while (video.size >= 0 || audio.size >= 0) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val cursor = when {
                    video.size < 0 -> audio
                    audio.size < 0 -> video
                    video.timeUs <= audio.timeUs -> video
                    else -> audio
                }
                info.set(0, cursor.size, cursor.timeUs, cursor.flags)
                muxer.writeSampleData(cursor.outputTrack, cursor.buffer, info)
                cursor.extractor.advance()
                cursor.load()
            }
            muxer.stop()
            muxer.release()
            muxer = null
            MediaOutputValidator.validate(output, videoTrack.mime, audioTrack.mime)
            return output
        } catch (failure: EngineFailure) {
            output.delete()
            throw failure
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            output.delete()
            throw cancelled
        } catch (error: SecurityException) {
            output.delete()
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "write_output", EngineErrorCategory.STORAGE, error)
        } catch (error: IllegalArgumentException) {
            output.delete()
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "mux_tracks", EngineErrorCategory.UNSUPPORTED_FORMAT, error)
        } catch (error: OutOfMemoryError) {
            output.delete()
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "allocate_sample_buffer", EngineErrorCategory.INTERNAL, error)
        } catch (error: Exception) {
            output.delete()
            val category = if (error is java.io.IOException) EngineErrorCategory.STORAGE else EngineErrorCategory.INTERNAL
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "mux_tracks", category, error)
        } finally {
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            videoExtractor.release()
            audioExtractor.release()
        }
    }

    private fun sampleBuffer(format: MediaFormat): ByteBuffer {
        val requested = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(DEFAULT_SAMPLE_CAPACITY)
        } else DEFAULT_SAMPLE_CAPACITY
        if (requested > MAX_SAMPLE_CAPACITY) {
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "allocate_sample_buffer", EngineErrorCategory.UNSUPPORTED_FORMAT, IllegalArgumentException("Sample exceeds safe buffer limit"))
        }
        return ByteBuffer.allocateDirect(requested)
    }
}

/** Keeps MediaCodec.BufferInfo out of the engine's routing surface while preserving muxer sample metadata. */
private object MediaCodecBufferInfoFactory {
    fun create() = android.media.MediaCodec.BufferInfo()
}

object MediaOutputValidator {
    fun validate(file: File, expectedVideoMime: String, expectedAudioMime: String) {
        if (!file.isFile || file.length() <= 0L) {
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "validate_output", EngineErrorCategory.INVALID_INPUT, IllegalStateException("Muxer produced an empty output"))
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var videoFound = false
            var audioFound = false
            var videoDuration = 0L
            var audioDuration = 0L
            var videoIndex = -1
            var audioIndex = -1
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT) ?: continue
                if (mime.startsWith("video/")) {
                    videoFound = mime == expectedVideoMime
                    videoIndex = index
                    videoDuration = format.longOrZero(MediaFormat.KEY_DURATION)
                }
                if (mime.startsWith("audio/")) {
                    audioFound = mime == expectedAudioMime
                    audioIndex = index
                    audioDuration = format.longOrZero(MediaFormat.KEY_DURATION)
                }
            }
            if (!videoFound || !audioFound || extractor.trackCount < 2 || videoDuration <= 0L || audioDuration <= 0L) {
                throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "validate_output", EngineErrorCategory.INVALID_INPUT, IllegalStateException("Output track validation failed"))
            }
            for (index in listOf(videoIndex, audioIndex)) {
                extractor.selectTrack(index)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                if (extractor.sampleTrackIndex != index || extractor.sampleTime < 0L) {
                    throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "validate_output", EngineErrorCategory.INVALID_INPUT, IllegalStateException("Output track has no readable samples"))
                }
                extractor.unselectTrack(index)
            }
        } catch (failure: EngineFailure) {
            throw failure
        } catch (error: Exception) {
            throw EngineFailure(MediaEngineId.ANDROID_MEDIA, "validate_output", EngineErrorCategory.INVALID_INPUT, error)
        } finally {
            extractor.release()
        }
    }

    private fun MediaFormat.longOrZero(key: String): Long = runCatching { getLong(key) }.getOrDefault(0L)
}
