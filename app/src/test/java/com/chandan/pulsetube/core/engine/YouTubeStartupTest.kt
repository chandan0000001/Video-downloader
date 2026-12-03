package com.chandan.pulsetube.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class YouTubeStartupTest {
    @Test
    fun extractorMessagesDoNotExtendTheStartupDeadline() {
        val activity = YtDlpActivity(startedAt = 0L)
        activity.observe("[youtube] Requesting player response", now = 24_900L)
        activity.observe("PulseTransfer|avc1|0|100|NA|NA|NA", now = 24_999L)

        assertThrows(IOException::class.java) {
            activity.check(now = 25_000L, startupTimeoutMs = 25_000L, stallTimeoutMs = null)
        }
    }

    @Test
    fun realBytesStartTheTransferAndRepeatedCountsDoNotHideAStall() {
        val activity = YtDlpActivity(startedAt = 0L)
        activity.observe("PulseTransfer|avc1|32|100|NA|500|NA", now = 1_000L)
        activity.check(now = 32_000L, startupTimeoutMs = 25_000L, stallTimeoutMs = 75_000L)
        activity.observe("PulseTransfer|avc1|32|100|NA|0|NA", now = 75_999L)

        assertThrows(IOException::class.java) {
            activity.check(now = 76_000L, startupTimeoutMs = 25_000L, stallTimeoutMs = 75_000L)
        }
    }

    @Test
    fun ffmpegProcessingDoesNotTriggerTheNetworkWatchdog() {
        val activity = YtDlpActivity(startedAt = 0L)
        activity.observe("[Merger] Merging formats", now = 1_000L)
        activity.check(now = 200_000L, startupTimeoutMs = 25_000L, stallTimeoutMs = 75_000L)
    }

    @Test
    fun cachedMetadataIsScopedByLinkAndSessionAndExpires() {
        var now = 0L
        val cache = YouTubePreviewInfo { now }
        val url = "https://www.youtube.com/watch?v=example"
        cache.store(url, authenticated = true, rawInfo = """{"id":"example"}""")

        assertNull(cache.get(url, authenticated = false))
        assertNull(cache.get("$url-other", authenticated = true))
        assertEquals("""{"id":"example"}""", cache.get(url, authenticated = true))
        now = 300_000L
        assertNull(cache.get(url, authenticated = true))
    }

    @Test
    fun cacheRetainsLargePreviewsWhileEvictingTheOldest() {
        val cache = YouTubePreviewInfo { 0L }
        val largePreview = "x".repeat(1_700_000)
        assertEquals(true, cache.store("first", authenticated = false, rawInfo = largePreview))
        assertEquals(largePreview, cache.get("first", authenticated = false))
        for (index in 2..4) cache.store("preview-$index", authenticated = false, rawInfo = "{}")
        assertNull(cache.get("first", authenticated = false))
    }
}
