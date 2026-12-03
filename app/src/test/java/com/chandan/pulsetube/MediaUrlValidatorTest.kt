package com.chandan.pulsetube

import com.chandan.pulsetube.core.url.MediaUrlValidator
import com.chandan.pulsetube.core.url.ParsedMediaLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUrlValidatorTest {

    @Test
    fun parsesYouTubeVariantsAndMusic() {
        val watch = MediaUrlValidator.parseLink("https://www.youtube.com/watch?v=BjL7AuPsmEk&list=PL12345678")
        assertTrue(watch is ParsedMediaLink.YouTubeVideo)
        assertEquals("BjL7AuPsmEk", (watch as ParsedMediaLink.YouTubeVideo).videoId)
        assertFalse(watch.isMusic)

        val shorts = MediaUrlValidator.parseLink("https://youtube.com/shorts/BjL7AuPsmEk")
        assertTrue(shorts is ParsedMediaLink.YouTubeVideo)

        val livePath = MediaUrlValidator.parseLink("https://www.youtube.com/live/BjL7AuPsmEk")
        assertTrue(livePath is ParsedMediaLink.YouTubeVideo)

        val ytMusic = MediaUrlValidator.parseLink("https://music.youtube.com/watch?v=BjL7AuPsmEk")
        assertTrue((ytMusic as ParsedMediaLink.YouTubeVideo).isMusic)

        val playlist = MediaUrlValidator.parseLink("https://www.youtube.com/playlist?list=PLrEnWoR732-BHrPp_QLgkMNl8774J565P")
        assertTrue(playlist is ParsedMediaLink.YouTubePlaylist)
    }

    @Test
    fun parsesInstagramPostsReelsStoriesHighlightsLiveAudio() {
        val reel = MediaUrlValidator.parseLink("https://www.instagram.com/reel/DfKrPGwk3QT/?igsh=abc")
        assertTrue(reel is ParsedMediaLink.InstagramMedia)
        assertEquals("reel", (reel as ParsedMediaLink.InstagramMedia).category)

        val story = MediaUrlValidator.parseLink("https://www.instagram.com/stories/cristiano/9876543210")
        assertTrue(story is ParsedMediaLink.InstagramMedia)
        assertEquals("story", (story as ParsedMediaLink.InstagramMedia).category)

        val highlight = MediaUrlValidator.parseLink("https://www.instagram.com/stories/highlights/17999999999/")
        assertTrue(highlight is ParsedMediaLink.InstagramMedia)
        assertEquals("highlight", (highlight as ParsedMediaLink.InstagramMedia).category)

        val live = MediaUrlValidator.parseLink("https://www.instagram.com/someone/live/")
        assertTrue(live is ParsedMediaLink.InstagramLive)

        val audio = MediaUrlValidator.parseLink("https://www.instagram.com/reels/audio/879646403986034/")
        assertTrue(audio is ParsedMediaLink.InstagramAudio)
    }

    @Test
    fun parsesTwitterStatusAndWebStatus() {
        val x = MediaUrlValidator.parseLink("https://x.com/SpaceX/status/1852000000000000000?s=20")
        assertTrue(x is ParsedMediaLink.TwitterStatus)
        assertEquals("1852000000000000000", (x as ParsedMediaLink.TwitterStatus).statusId)

        val web = MediaUrlValidator.parseLink("https://x.com/i/web/status/1852000000000000000")
        assertTrue(web is ParsedMediaLink.TwitterStatus)
    }

    @Test
    fun blocksSsrfLocalhostPrivateIpsAndUserinfoConfusion() {
        assertFalse(MediaUrlValidator.isSafeExternalUrl("http://127.0.0.1:8080/admin"))
        assertFalse(MediaUrlValidator.isSafeExternalUrl("http://169.254.169.254/latest/meta-data/"))
        assertFalse(MediaUrlValidator.isSafeExternalUrl("http://100.64.0.1/internal"))
        assertFalse(MediaUrlValidator.isSafeExternalUrl("https://127.0.0.1\\@www.youtube.com/watch?v=BjL7AuPsmEk"))
        assertFalse(MediaUrlValidator.isSafeExternalUrl("https://user:pass@youtube.com/watch?v=BjL7AuPsmEk"))
        assertFalse(MediaUrlValidator.isSafeExternalUrl("file:///etc/passwd"))
        assertTrue(MediaUrlValidator.isSafeExternalUrl("https://www.youtube.com/watch?v=BjL7AuPsmEk"))
    }
}
