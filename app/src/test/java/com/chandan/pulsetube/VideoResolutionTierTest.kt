package com.chandan.pulsetube

import com.chandan.pulsetube.core.engine.VideoResolutionTier
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoResolutionTierTest {

    @Test
    fun classifiesCinemaTwoToOneUltrawideCorrectly() {
        // Exact dimensions observed on YouTube watch?v=hmCRMKWZR2s
        assertEquals(2160, VideoResolutionTier.classify(3840, 1920, null))
        assertEquals(1440, VideoResolutionTier.classify(2560, 1280, null))
        assertEquals(1080, VideoResolutionTier.classify(1920, 960, null))
        assertEquals(720, VideoResolutionTier.classify(1280, 640, null))
        assertEquals(480, VideoResolutionTier.classify(854, 428, null))
        assertEquals(360, VideoResolutionTier.classify(640, 320, null))
    }

    @Test
    fun classifiesPortraitAndClassicAndStandardSixteenByNineCorrectly() {
        // Standard 16:9
        assertEquals(1080, VideoResolutionTier.classify(1920, 1080, "1080p60"))
        assertEquals(720, VideoResolutionTier.classify(1280, 720, "720p"))
        // 9:16 Vertical Shorts / Reels
        assertEquals(1080, VideoResolutionTier.classify(1080, 1920, null))
        assertEquals(720, VideoResolutionTier.classify(720, 1280, null))
        // 4:3 Classic
        assertEquals(1080, VideoResolutionTier.classify(1440, 1080, null))
        assertEquals(720, VideoResolutionTier.classify(960, 720, null))
        assertEquals(480, VideoResolutionTier.classify(640, 480, null))
        assertEquals(360, VideoResolutionTier.classify(480, 360, null))
        // Height-only fallback
        assertEquals(1440, VideoResolutionTier.classify(0, 1440, null))
    }
}
