package com.chandan.pulsetube.core.engine

import android.os.SystemClock
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.IOException

internal class YtDlpActivity(private val startedAt: Long) {
    private var lastBytes: Long? = null
    private var lastTransferAt = startedAt
    private var processing = false

    @Synchronized
    fun observe(line: String, now: Long) {
        if (line.startsWith("[Merger]") || line.startsWith("[ExtractAudio]") ||
            line.startsWith("[VideoRemuxer]")
        ) {
            processing = true
            return
        }
        if (!line.startsWith("${YtDlpTransferSample.PREFIX}|")) return
        val bytes = line.split('|', limit = 4).getOrNull(2)?.toLongOrNull() ?: return
        if (bytes > 0L && bytes != lastBytes) {
            lastBytes = bytes
            lastTransferAt = now
            processing = false
        }
    }

    @Synchronized
    fun check(now: Long, startupTimeoutMs: Long?, stallTimeoutMs: Long?) {
        if (processing) return
        if (lastBytes == null && startupTimeoutMs != null && now - startedAt >= startupTimeoutMs) {
            throw IOException("The media server took too long to prepare this link. Try again.")
        }
        if (lastBytes != null && stallTimeoutMs != null && now - lastTransferAt >= stallTimeoutMs) {
            throw IOException("The media server stopped sending data. Retry the download.")
        }
    }
}

internal suspend fun executeYtDlp(
    request: YoutubeDLRequest,
    processId: String,
    startupTimeoutMs: Long? = null,
    stallTimeoutMs: Long? = null,
    progress: ((Float, Long, String) -> Unit)? = null
): YoutubeDLResponse = coroutineScope {
    val engine = YoutubeDL.getInstance()
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            engine.destroyProcessById(processId)
        }
    }
    val activity = YtDlpActivity(SystemClock.elapsedRealtime())
    val watchdog = if (startupTimeoutMs != null || stallTimeoutMs != null) {
        launch {
            while (true) {
                delay(1_000L)
                activity.check(SystemClock.elapsedRealtime(), startupTimeoutMs, stallTimeoutMs)
            }
        }
    } else null

    val callback: ((Float, Long, String) -> Unit)? = if (watchdog == null) progress else { percent, eta, line ->
        activity.observe(line, SystemClock.elapsedRealtime())
        progress?.invoke(percent, eta, line)
    }

    try {
        engine.execute(request, processId, callback)
    } finally {
        val context = currentCoroutineContext()
        watchdog?.cancel()
        watcher.cancel()
        context.ensureActive()
    }
}
