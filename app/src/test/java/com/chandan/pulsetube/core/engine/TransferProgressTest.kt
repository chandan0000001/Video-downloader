package com.chandan.pulsetube.core.engine

import com.chandan.pulsetube.core.model.DownloadStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferProgressTest {
    @Test
    fun audioProgressBecomesVisibleWhenVideoFinishes() {
        val progress = VideoTrackProgress()

        progress.update(isAudio = true, bytes = 30, total = 100)
        val video = progress.update(isAudio = false, bytes = 900, total = 1_000)
        assertEquals(DownloadStage.DOWNLOADING, video.stage)
        assertEquals(90, video.percent)

        val audio = progress.update(isAudio = false, bytes = 1_000, total = 1_000, finished = true)
        assertEquals(DownloadStage.DOWNLOADING_AUDIO, audio.stage)
        assertEquals(30, audio.percent)
        assertEquals(60, progress.update(isAudio = true, bytes = 60, total = 100).percent)
    }

    @Test
    fun lateParallelSamplesDoNotRewindTheSameTrack() {
        val progress = VideoTrackProgress()

        progress.update(isAudio = false, bytes = 400, total = 1_000)
        assertEquals(40, progress.update(isAudio = false, bytes = 350, total = 1_000).percent)

        assertNull(progress.update(isAudio = false, bytes = 0, total = -1).percent)
        assertEquals(10, progress.update(isAudio = false, bytes = 100, total = 1_000).percent)
    }

    @Test
    fun fallbackUsesActualAudioBytesAndEstimate() {
        val sample = YtDlpTransferSample.parse("PulseTransfer|none|25|NA|100|24576.8|3", audioOnly = false)

        assertEquals(YtDlpTransferSample(DownloadStage.DOWNLOADING_AUDIO, 25, 24576.8, 3), sample)
    }

    @Test
    fun fallbackDoesNotInventProgressWhenServerOmitsLength() {
        val sample = YtDlpTransferSample.parse("PulseTransfer|avc1|128|NA|NA|NA|NA", audioOnly = false)

        assertEquals(YtDlpTransferSample(DownloadStage.DOWNLOADING, null, 0.0, 0), sample)
        assertNull(YtDlpTransferSample.parse("[download] Destination: example.mp4", audioOnly = false))
    }
}
