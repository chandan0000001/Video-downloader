package com.pulsetube.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pulsetube.PulseTubeApp
import com.pulsetube.R
import com.pulsetube.core.cookies.CookieVault
import com.pulsetube.core.model.AudioCodecFormat
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Test-only harness. Synthetic clips are generated from FFmpeg testsrc/sine signals. */
@RunWith(AndroidJUnit4::class)
class MediaProcessingHarnessTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun ytDlpRuntimeInitializesIndependently() {
        runBlocking {
            val app = context.applicationContext as PulseTubeApp
            app.awaitYtDlpReady()
            assertEquals(EngineState.READY, app.ytDlpEngine.state.value)
            val runtime = File(context.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
            val bundledHash = context.resources.openRawResource(com.yausername.youtubedl_android.R.raw.ytdlp).use(::sha256)
            assertTrue(runtime.isFile)
            assertTrue(runtime.inputStream().use(::sha256).contentEquals(bundledHash))
        }
    }

    @Test
    fun cookieVaultEncryptsPersistentJarAndDeletesPlaintextLease() = runBlocking {
        val vault = CookieVault(context)
        vault.clearCookies(com.pulsetube.core.model.MediaPlatform.INSTAGRAM)
        val cookieValue = "private-session-${System.nanoTime()}"
        val netscape = "# Netscape HTTP Cookie File\n.instagram.com\tTRUE\t/\tTRUE\t2000000000\tsessionid\t$cookieValue\n"
        try {
            assertTrue(vault.importNetscapeCookies(com.pulsetube.core.model.MediaPlatform.INSTAGRAM, netscape))
            val persisted = File(context.filesDir, "cookies/ig_cookies.enc")
            assertTrue(persisted.isFile)
            assertFalse(persisted.readBytes().toString(Charsets.ISO_8859_1).contains(cookieValue))

            var lease: File? = null
            vault.withCookieFile(com.pulsetube.core.model.MediaPlatform.INSTAGRAM) { file ->
                assertNotNull(file)
                lease = file
                assertTrue(requireNotNull(file).readText().contains(cookieValue))
            }
            assertFalse(requireNotNull(lease).exists())
        } finally {
            vault.clearCookies(com.pulsetube.core.model.MediaPlatform.INSTAGRAM)
        }
    }

    @Test
    fun cookieVaultMigratesExistingPlaintextSessionWithoutLoggingOut() = runBlocking {
        val platform = com.pulsetube.core.model.MediaPlatform.YOUTUBE
        val vault = CookieVault(context)
        vault.clearCookies(platform)
        val value = "legacy-session-${System.nanoTime()}"
        val legacy = File(context.filesDir, "cookies/yt_cookies.txt")
        val encrypted = File(context.filesDir, "cookies/yt_cookies.enc")
        try {
            legacy.writeText("# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t2000000000\tSAPISID\t$value\n")
            CookieVault(context)
            assertTrue(encrypted.isFile)
            assertFalse(legacy.exists())
            assertFalse(encrypted.readBytes().toString(Charsets.ISO_8859_1).contains(value))
            vault.withCookieFile(platform) { file ->
                assertTrue(requireNotNull(file).readText().contains(value))
            }
        } finally {
            vault.clearCookies(platform)
        }
    }

    @Test
    fun h264AndAacAreStreamCopiedIntoMp4() {
        runBlocking {
        val work = fixtureDirectory()
        val output = MediaProcessingRouter.mergeVideoAndAudio(
            context, asset(work, "video_h264.mp4"), asset(work, "audio_aac.m4a"), File(work, "merged.mp4")
        )
        assertEquals("mp4", output.extension)
        assertTrue(output.length() > 0L)
        MediaOutputValidator.validate(output, "video/avc", "audio/mp4a-latm")
        work.deleteRecursively()
        }
    }

    @Test
    fun nativePacketCopyProducesValidatedMp4() {
        runBlocking {
            val work = fixtureDirectory()
            val output = NativeMediaBridge.mergeVideoAndAudio(
                context, asset(work, "video_h264.mp4"), asset(work, "audio_aac.m4a"), File(work, "native.mp4")
            )
            assertTrue(output.length() > 0L)
            MediaOutputValidator.validate(output, "video/avc", "audio/mp4a-latm")
            work.deleteRecursively()
        }
    }

    @Test
    fun nativePacketCopySupportsWebmStreams() {
        runBlocking {
            val work = fixtureDirectory()
            val output = NativeMediaBridge.mergeVideoAndAudio(
                context, asset(work, "video_vp9.webm"), asset(work, "audio_opus.webm"), File(work, "native.webm")
            )
            assertTrue(output.length() > 0L)
            MediaOutputValidator.validate(output, "video/x-vnd.on2.vp9", "audio/opus")
            work.deleteRecursively()
        }
    }

    @Test
    fun nativeEngineReportsUnsupportedContainerAndStorageFailure() {
        runBlocking {
            val work = fixtureDirectory()
            val video = asset(work, "video_h264.mp4")
            val audio = asset(work, "audio_aac.m4a")
            try {
                NativeMediaBridge.mergeVideoAndAudio(context, video, audio, File(work, "out.unsupported"))
                throw AssertionError("Unsupported output container unexpectedly succeeded")
            } catch (error: EngineFailure) {
                assertEquals(EngineErrorCategory.UNSUPPORTED_FORMAT, error.category)
            }
            val blockedParent = File(work, "not-a-directory").apply { writeText("x") }
            try {
                NativeMediaBridge.mergeVideoAndAudio(context, video, audio, File(blockedParent, "out.mp4"))
                throw AssertionError("Invalid output directory unexpectedly succeeded")
            } catch (error: EngineFailure) {
                assertEquals(EngineErrorCategory.STORAGE, error.category)
            } finally {
                work.deleteRecursively()
            }
        }
    }

    @Test
    fun vp9AndOpusAreStreamCopiedIntoWebm() {
        runBlocking {
        val work = fixtureDirectory()
        val output = MediaProcessingRouter.mergeVideoAndAudio(
            context, asset(work, "video_vp9.webm"), asset(work, "audio_opus.webm"), File(work, "merged.mp4")
        )
        assertEquals("webm", output.extension)
        MediaOutputValidator.validate(output, "video/x-vnd.on2.vp9", "audio/opus")
        work.deleteRecursively()
        }
    }

    @Test
    fun m4aCanBeConvertedToMp3AndWavByLegacyFallback() {
        runBlocking {
        val work = fixtureDirectory()
        val app = context.applicationContext as PulseTubeApp
        app.awaitLegacyFfmpegReady()
        val input = asset(work, "audio_aac.m4a")
        val mp3 = MediaProcessingRouter.convertAudio(context, input, null, File(work, "converted.mp3"), AudioCodecFormat.MP3, 128)
        val wav = MediaProcessingRouter.convertAudio(context, input, null, File(work, "converted.wav"), AudioCodecFormat.WAV, 128)
        assertTrue(mp3.length() > 0L)
        assertTrue(wav.length() > mp3.length())
        work.deleteRecursively()
        }
    }

    @Test
    fun legacyFfmpegCanEmbedWebpCoverArt() {
        runBlocking {
            val work = fixtureDirectory()
            val app = context.applicationContext as PulseTubeApp
            app.awaitLegacyFfmpegReady()
            val input = asset(work, "audio_aac.m4a")
            val cover = File(work, "cover.webp")
            context.resources.openRawResource(R.drawable.pulsetube_media_art).use { source -> cover.outputStream().use(source::copyTo) }
            val output = MediaProcessingRouter.convertAudio(context, input, cover, File(work, "with-cover.mp3"), AudioCodecFormat.MP3, 128)
            assertTrue(output.length() > 0L)
            val hasId3CoverFrame = output.readBytes().toString(Charsets.ISO_8859_1).contains("APIC")
            try {
                assertTrue("MP3 should contain the attached ID3 cover frame", hasId3CoverFrame)
                val runtimeLibraryDirectory = File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
                assertTrue(File(runtimeLibraryDirectory, ".pulse-webp-1.6.0").isFile)
                for (name in listOf("libsharpyuv.so", "libwebp.so", "libwebpdecoder.so", "libwebpdemux.so", "libwebpmux.so")) {
                    val packaged = File(context.applicationInfo.nativeLibraryDir, name)
                    val staged = File(runtimeLibraryDirectory, name)
                    assertTrue("$name should be staged from the 16 KB build", staged.isFile)
                    assertTrue("$name staged file should match its packaged replacement", packaged.readBytes().contentEquals(staged.readBytes()))
                }
            } finally {
                work.deleteRecursively()
            }
        }
    }

    @Test
    fun corruptedInputIsRejectedWithoutFfmpegRetry() {
        runBlocking {
        val work = fixtureDirectory()
        val bad = File(work, "corrupted.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val audio = asset(work, "audio_aac.m4a")
        try {
            MediaProcessingRouter.mergeVideoAndAudio(context, bad, audio, File(work, "out.mp4"))
            throw AssertionError("Corrupted input unexpectedly succeeded")
        } catch (error: EngineFailure) {
            assertEquals(EngineErrorCategory.INVALID_INPUT, error.category)
        } finally {
            work.deleteRecursively()
        }
        }
    }

    private fun fixtureDirectory(): File = File(context.cacheDir, "media-harness-${System.nanoTime()}").apply { mkdirs() }

    private fun asset(directory: File, name: String): File = File(directory, name).also { output ->
        InstrumentationRegistry.getInstrumentation().context.assets.open("media/$name").use { input ->
            FileOutputStream(output).use { destination -> input.copyTo(destination) }
        }
    }

    private fun sha256(input: java.io.InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        input.use { stream ->
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }
}
