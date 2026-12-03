package com.chandan.pulsetube

import com.chandan.pulsetube.core.cookies.CookieFormatter
import com.chandan.pulsetube.core.model.MediaPlatform
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieVaultTest {

    @Test
    fun detectsRequiredPlatformSessionTokensAndFormatsNetscape() {
        val igEntries = CookieFormatter.parseRawCookieHeader(
            "instagram.com",
            "csrftoken=abc123; sessionid=99887766%3Axyz; ds_user=test_handle"
        )
        assertTrue(CookieFormatter.hasValidSession(MediaPlatform.INSTAGRAM, igEntries))
        assertFalse(CookieFormatter.hasValidSession(MediaPlatform.TWITTER, igEntries))

        val netscape = CookieFormatter.buildNetscapeContent(igEntries)
        assertTrue(netscape.contains(".instagram.com\tTRUE\t/\tTRUE\t"))
        assertTrue(CookieFormatter.hasValidSessionInNetscapeText(MediaPlatform.INSTAGRAM, netscape))

        val ytEntries = CookieFormatter.parseRawCookieHeader("youtube.com", "PREF=f4=40000; SAPISID=123456/ABC")
        assertTrue(CookieFormatter.hasValidSession(MediaPlatform.YOUTUBE, ytEntries))

        val xEntries = CookieFormatter.parseRawCookieHeader("x.com", "guest_id=v1; auth_token=tok12345")
        assertTrue(CookieFormatter.hasValidSession(MediaPlatform.TWITTER, xEntries))
    }
}
