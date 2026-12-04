package com.pulsetube.core.engine

import com.pulsetube.core.url.MediaUrlValidator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

internal class MediaHttpException(val status: Int, retryAfter: String?) : IOException(
    when (status) {
        429 -> "The media server is limiting requests (HTTP 429). Try again later."
        503 -> if (retryAfter != null) "The media server is temporarily unavailable. Try again later." else "Media server returned HTTP 503."
        else -> "Media server returned HTTP $status."
    }
) {
    val serverAskedToWait = status == 429 || (status == 503 && retryAfter != null)
    val mayBeExpired = status in setOf(401, 403, 404, 410)
}

internal class DirectMediaDownloader(private val client: OkHttpClient) {
    private companion object {
        // Smaller chunks let medium-sized audio tracks use multiple bounded range requests too.
        const val RANGE_BYTES = 2L * 1024 * 1024
        const val LANES = 4
        const val BUFFER_BYTES = 128 * 1024
        val sockets = Semaphore(12)
        val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""")
    }

    private data class ByteRange(val start: Long, val end: Long, val total: Long)
    private sealed interface InitialResponse {
        data class Complete(val mimeType: String?) : InitialResponse
        data class Parallel(val total: Long, val etag: String?, val mimeType: String?) : InitialResponse
        data object RetryWithFullRequest : InitialResponse
    }
    private class RangesUnavailable : IOException("The server did not return the requested byte range.")

    suspend fun download(
        url: String,
        file: File,
        allowParallel: Boolean,
        onProgress: (received: Long, total: Long) -> Unit = { _, _ -> }
    ): String? {
        require(MediaUrlValidator.isSafeExternalUrl(url)) { "Invalid media URL." }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
            .header("Accept-Encoding", "identity")
            .build()

        if (allowParallel) {
            // An open-ended range also lets us use the original response for small files and servers that ignore Range.
            val initial = request(request.newBuilder().header("Range", "bytes=0-").build()) { response ->
                when (response.code) {
                    200 -> InitialResponse.Complete(copyFull(response, file, onProgress))
                    206 -> {
                        val range = response.byteRange()
                        when {
                            range == null || range.start != 0L || range.end != range.total - 1 ->
                                InitialResponse.RetryWithFullRequest
                            range.total <= RANGE_BYTES ->
                                InitialResponse.Complete(copyFull(response, file, onProgress, range.total))
                            else -> InitialResponse.Parallel(
                                range.total,
                                response.header("ETag")?.takeUnless { it.startsWith("W/", true) },
                                response.mediaType()
                            )
                        }
                    }
                    400, 405, 416, 501 -> InitialResponse.RetryWithFullRequest
                    else -> throw response.failure()
                }
            }
            when (initial) {
                is InitialResponse.Complete -> return initial.mimeType
                is InitialResponse.Parallel -> {
                    try {
                        downloadRanges(request, file, initial, onProgress)
                        return initial.mimeType
                    } catch (_: RangesUnavailable) {
                        onProgress(0, -1)
                    } catch (_: SocketTimeoutException) {
                        currentCoroutineContext().ensureActive()
                        onProgress(0, -1)
                    }
                }
                InitialResponse.RetryWithFullRequest -> Unit
            }
        }

        return request(request) { response ->
            if (response.code != 200) throw response.failure()
            copyFull(response, file, onProgress)
        }
    }

    private suspend fun downloadRanges(
        baseRequest: Request,
        file: File,
        probe: InitialResponse.Parallel,
        onProgress: (Long, Long) -> Unit
    ) = coroutineScope {
        RandomAccessFile(file, "rw").use { it.setLength(probe.total) }
        val rangeCount = (probe.total - 1) / RANGE_BYTES + 1
        val next = AtomicLong()
        val received = AtomicLong()
        onProgress(0, probe.total)
        List(min(LANES.toLong(), rangeCount).toInt()) {
            async {
                val context = currentCoroutineContext()
                val buffer = ByteArray(BUFFER_BYTES)
                RandomAccessFile(file, "rw").use { output ->
                    while (true) {
                        context.ensureActive()
                        val index = next.getAndIncrement()
                        if (index >= rangeCount) break
                        val start = index * RANGE_BYTES
                        val end = start + min(RANGE_BYTES, probe.total - start) - 1
                        val rangeRequest = baseRequest.newBuilder()
                            .header("Range", "bytes=$start-$end")
                            .apply { probe.etag?.let { header("If-Range", it) } }
                            .build()
                        request(rangeRequest) { response ->
                            if (response.code != 206 && response.code !in setOf(200, 400, 405, 412, 416, 501)) {
                                throw response.failure()
                            }
                            val etag = response.header("ETag")
                            if (response.code != 206 || response.byteRange() != ByteRange(start, end, probe.total) ||
                                (probe.etag != null && etag != null && etag != probe.etag)
                            ) {
                                throw RangesUnavailable()
                            }
                            response.mediaType()
                            output.seek(start)
                            copy(response, end - start + 1, buffer, output::write) { size ->
                                onProgress(received.addAndGet(size), probe.total)
                            }
                        }
                    }
                }
            }
        }.awaitAll()
        Unit
    }

    private suspend fun copyFull(
        response: Response,
        file: File,
        onProgress: (Long, Long) -> Unit,
        length: Long = response.body?.contentLength() ?: -1
    ): String? {
        val mime = response.mediaType()
        var received = 0L
        onProgress(0, length)
        file.outputStream().use { output ->
            copy(response, length, ByteArray(BUFFER_BYTES), output::write) { size ->
                received += size
                onProgress(received, length)
            }
        }
        return mime
    }

    private suspend fun copy(
        response: Response,
        length: Long,
        buffer: ByteArray,
        write: (ByteArray, Int, Int) -> Unit,
        onBytes: (Long) -> Unit
    ) {
        val context = currentCoroutineContext()
        val input = response.body?.byteStream() ?: throw IOException("Empty media response.")
        var remaining = length
        var received = 0L
        while (true) {
            context.ensureActive()
            val count = input.read(buffer)
            if (count == -1) break
            if (length >= 0 && count > remaining) throw IOException("Media response exceeded its declared size.")
            write(buffer, 0, count)
            remaining -= count
            received += count
            onBytes(count.toLong())
        }
        if (received == 0L || (length >= 0 && remaining != 0L)) {
            throw IOException("Media response was incomplete.")
        }
    }

    private suspend fun <T> request(request: Request, read: suspend (Response) -> T): T =
        sockets.withPermit {
            coroutineScope {
                val call = client.newCall(request)
                // Cancel the socket even when execute() or a response read is blocked.
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
                try {
                    call.execute().use { read(it) }
                } finally {
                    watcher.cancel()
                }
            }
        }

    private fun Response.byteRange(): ByteRange? {
        val match = header("Content-Range")?.let(contentRange::matchEntire) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        return ByteRange(start, end, total).takeIf { start <= end && end < total }
    }

    private fun Response.mediaType(): String? {
        val type = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        if (type != null && (type.startsWith("text/") || "json" in type || "mpegurl" in type || "dash+xml" in type)) {
            throw IOException("The server returned a page or stream manifest instead of a media file.")
        }
        return type
    }

    private fun Response.failure() = MediaHttpException(code, header("Retry-After"))
}
