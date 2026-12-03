package com.chandan.pulsetube.core.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue

class DirectMediaDownloaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val url = "https://media.example.com/clip.mp4"
    private val type = "video/mp4".toMediaType()
    private val rangeSize = 8 * 1024 * 1024

    @Test
    fun completeResponseToRangeIsReused() = runBlocking(Dispatchers.IO) {
        val calls = ConcurrentLinkedQueue<String>()
        val payload = ByteArray(512) { it.toByte() }
        val transfer = downloader { request ->
            calls += request.header("Range").orEmpty()
            response(request, 200, payload)
        }
        val file = folder.newFile()

        assertEquals("video/mp4", transfer.download(url, file, true))
        assertEquals(listOf("bytes=0-"), calls.toList())
        assertArrayEquals(payload, file.readBytes())
    }

    @Test
    fun validRangesWriteEachSegmentAtItsOwnOffset() = runBlocking(Dispatchers.IO) {
        val payload = ByteArray(rangeSize * 2 + 123) { (it xor (it ushr 16)).toByte() }
        val ranges = ConcurrentLinkedQueue<String>()
        val transfer = downloader { request ->
            val range = requireNotNull(request.header("Range"))
            ranges += range
            val start = range.substringAfter('=').substringBefore('-').toInt()
            val end = range.substringAfter('-').toIntOrNull() ?: payload.lastIndex
            if (range != "bytes=0-") assertEquals("\"clip\"", request.header("If-Range"))
            response(request, 206, payload.copyOfRange(start, end + 1), "bytes $start-$end/${payload.size}")
        }
        val file = folder.newFile()

        transfer.download(url, file, true)

        assertArrayEquals(payload, file.readBytes())
        assertEquals(4, ranges.size)
    }

    @Test
    fun mismatchedPartialResponseRestartsWithOneFullRequest() = runBlocking(Dispatchers.IO) {
        val payload = ByteArray(rangeSize + 123) { (it xor (it ushr 12)).toByte() }
        val calls = ConcurrentLinkedQueue<String>()
        val transfer = downloader { request ->
            val range = request.header("Range").orEmpty()
            calls += range
            when (range) {
                "bytes=0-" -> response(request, 206, payload, "bytes 0-${payload.lastIndex}/${payload.size}")
                "" -> response(request, 200, payload)
                else -> response(request, 206, byteArrayOf(1), "bytes 0-0/${payload.size}")
            }
        }
        val file = folder.newFile()

        transfer.download(url, file, true)

        assertArrayEquals(payload, file.readBytes())
        assertEquals(1, calls.count { it.isEmpty() })
    }

    @Test
    fun rateLimitStopsTransferWithoutSingleStreamRetry() = runBlocking(Dispatchers.IO) {
        val calls = ConcurrentLinkedQueue<String>()
        val transfer = downloader { request ->
            calls += request.header("Range").orEmpty()
            response(request, 429, byteArrayOf(), retryAfter = "60")
        }
        val file = folder.newFile()

        val error = runCatching { transfer.download(url, file, true) }.exceptionOrNull()

        assertTrue(error is MediaHttpException && error.serverAskedToWait)
        assertEquals(listOf("bytes=0-"), calls.toList())
    }

    @Test
    fun shortFullRangeIsRejected() = runBlocking(Dispatchers.IO) {
        val transfer = downloader { request ->
            response(request, 206, byteArrayOf(1, 2), "bytes 0-4/5")
        }

        val error = runCatching { transfer.download(url, folder.newFile(), true) }.exceptionOrNull()

        assertTrue(error is IOException && error.message.orEmpty().contains("incomplete"))
    }

    private fun downloader(response: (Request) -> Response): DirectMediaDownloader =
        DirectMediaDownloader(OkHttpClient.Builder().addInterceptor { response(it.request()) }.build())

    private fun response(
        request: Request,
        code: Int,
        content: ByteArray,
        contentRange: String? = null,
        retryAfter: String? = null
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .message("Test response")
        .code(code)
        .body(content.toResponseBody(type))
        .header("Content-Type", type.toString())
        .header("ETag", "\"clip\"")
        .apply {
            contentRange?.let { header("Content-Range", it) }
            retryAfter?.let { header("Retry-After", it) }
        }
        .build()
}
