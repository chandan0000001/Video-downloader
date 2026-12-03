package com.chandan.pulsetube

import com.chandan.pulsetube.core.error.MediaRestrictionClassifier
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.RestrictionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRestrictionClassifierTest {

    @Test
    fun detectsLiveAndDrmAsNonRetryable() {
        val live = MediaRestrictionClassifier.classify("This video is currently live", MediaPlatform.YOUTUBE)
        assertNotNull(live)
        assertEquals(RestrictionType.LIVE_STREAM, live!!.type)
        assertFalse(live.type.canRetryWithLogin)

        val drm = MediaRestrictionClassifier.classify("This video is DRM protected", MediaPlatform.YOUTUBE)
        assertNotNull(drm)
        assertEquals(RestrictionType.DRM_OR_PAID, drm!!.type)
        assertFalse(drm.type.canRetryWithLogin)
    }

    @Test
    fun detectsMembersOnlyPrivateAgeAndStoriesAsLoginUnlockable() {
        val members = MediaRestrictionClassifier.classify("Join this channel to get access to members-only content", MediaPlatform.YOUTUBE)
        assertEquals(RestrictionType.MEMBERS_ONLY, members!!.type)
        assertTrue(members.type.canRetryWithLogin)

        val igPrivate = MediaRestrictionClassifier.classify("This Account is Private", MediaPlatform.INSTAGRAM)
        assertEquals(RestrictionType.PRIVATE_OR_PROTECTED, igPrivate!!.type)
        assertTrue(igPrivate.type.canRetryWithLogin)

        val age = MediaRestrictionClassifier.classify("Sign in to confirm your age", MediaPlatform.YOUTUBE)
        assertEquals(RestrictionType.AGE_RESTRICTED, age!!.type)
        assertTrue(age.type.canRetryWithLogin)

        val story = MediaRestrictionClassifier.classify("Empty extraction", MediaPlatform.INSTAGRAM, usedSavedCookies = false, isStoryOrHighlight = true)
        assertEquals(RestrictionType.STORY_OR_HIGHLIGHT_LOGIN, story!!.type)
        assertTrue(story.type.canRetryWithLogin)
    }

    @Test
    fun avoidsFalsePositiveMembersMatchOnNormalWords() {
        val normal = MediaRestrictionClassifier.classify("Remember this song remix", MediaPlatform.YOUTUBE)
        assertNull(normal)
    }
}
