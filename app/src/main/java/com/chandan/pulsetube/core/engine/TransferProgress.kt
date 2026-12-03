package com.chandan.pulsetube.core.engine

import com.chandan.pulsetube.core.model.DownloadStage

internal data class TransferProgress(
    val stage: DownloadStage,
    val percent: Int? = null,
    val speed: String = "",
    val etaSeconds: Long = 0,
    val bytesPerSecond: Double = 0.0
)

internal class VideoTrackProgress {
    private data class Track(val bytes: Long = 0, val total: Long = -1, val finished: Boolean = false)

    private var video = Track()
    private var audio = Track()

    @Synchronized
    fun update(
        isAudio: Boolean,
        bytes: Long,
        total: Long,
        finished: Boolean = false,
        elapsedMs: Long = 0L
    ): TransferProgress {
        val previous = if (isAudio) audio else video
        val transferred = if (bytes > 0 && previous.total == total) maxOf(previous.bytes, bytes) else bytes
        val track = Track(transferred, total, finished)
        if (isAudio) audio = track else video = track
        val active = if (video.finished) audio else video
        val speed = if (elapsedMs >= 250L && !active.finished) active.bytes * 1000.0 / elapsedMs else 0.0
        val eta = if (active.total > active.bytes && speed >= 1024.0) ((active.total - active.bytes) / speed).toLong() else 0L
        return TransferProgress(
            stage = if (video.finished) DownloadStage.DOWNLOADING_AUDIO else DownloadStage.DOWNLOADING,
            percent = transferPercent(active.bytes, active.total),
            etaSeconds = eta,
            bytesPerSecond = speed
        )
    }
}

internal fun transferPercent(bytes: Long, total: Long): Int? =
    if (total <= 0) null else (100.0 * bytes / total).toInt().coerceIn(0, 100)

internal data class YtDlpTransferSample(
    val stage: DownloadStage,
    val percent: Int?,
    val bytesPerSecond: Double,
    val etaSeconds: Long
) {
    companion object {
        const val PREFIX = "PulseTransfer"
        const val TEMPLATE = "download:PulseTransfer|%(info.vcodec)s|%(progress.downloaded_bytes)s|" +
            "%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s"

        fun parse(line: String, audioOnly: Boolean): YtDlpTransferSample? {
            if (!line.startsWith("$PREFIX|")) return null
            val fields = line.split('|')
            if (fields.size != 7) return null
            val total = fields[3].toLongOrNull()?.takeIf { it > 0 }
                ?: fields[4].toLongOrNull()?.takeIf { it > 0 }
            val bytes = fields[2].toLongOrNull()
            val stage = if (audioOnly || fields[1] == "none") DownloadStage.DOWNLOADING_AUDIO else DownloadStage.DOWNLOADING
            return YtDlpTransferSample(
                stage = stage,
                percent = if (bytes != null && total != null) transferPercent(bytes, total) else null,
                bytesPerSecond = fields[5].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 0.0,
                etaSeconds = fields[6].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            )
        }
    }
}
