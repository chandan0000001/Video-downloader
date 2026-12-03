package com.chandan.pulsetube.core.error

import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.RestrictionNotice
import com.chandan.pulsetube.core.model.RestrictionType

object MediaRestrictionClassifier {

    private val MEMBERS_KEYWORDS = listOf(
        "members only",
        "members-only",
        "members on level",
        "join this channel",
        "channel membership",
        "subscriber-only",
        "subscribers only",
        "exclusive to subscribers",
        "close friends",
        "sponsorship"
    )

    private val PRIVATE_KEYWORDS = listOf(
        "private video",
        "this video is private",
        "private account",
        "account is private",
        "this account is private",
        "only available for registered users",
        "tweets are protected",
        "protected tweet",
        "account is protected",
        "not authorized to see this status",
        "you must follow"
    )

    private val AGE_KEYWORDS = listOf(
        "confirm your age",
        "age-restricted",
        "age restricted",
        "inappropriate for some users",
        "age_verification_required",
        "age_check_required",
        "nsfw"
    )

    private val LIVE_KEYWORDS = listOf(
        "live event will begin",
        "premiere will begin",
        "is currently live",
        "currently live",
        "this video is currently live",
        "waiting for live",
        "download of a live stream will not stop",
        "upcoming premiere",
        "this video is a live stream",
        "active live broadcast"
    )

    private val BOT_CHECK_KEYWORDS = listOf(
        "sign in to confirm you're not a bot",
        "confirm you’re not a bot",
        "confirm you are not a bot",
        "login_required",
        "requested content is not available, rate-limit",
        "checkpoint_required",
        "please log in to view",
        "unable to extract initial data"
    )

    private val COOKIE_EXPIRED_KEYWORDS = listOf(
        "cookies are no longer valid",
        "session has expired",
        "logged out",
        "invalid session",
        "http error 401",
        "http error 403"
    )

    private val DRM_KEYWORDS = listOf(
        "drm protected",
        "this video is drm",
        "purchase required",
        "requires payment",
        "youtube movies",
        "rental"
    )

    private val UNAVAILABLE_KEYWORDS = listOf(
        "video unavailable",
        "has been removed",
        "copyright",
        "not available in your country",
        "uploader has not made this video available",
        "account associated with this video has been terminated",
        "tweet has been deleted",
        "page isn't available"
    )

    fun classify(
        rawError: String?,
        platform: MediaPlatform,
        usedSavedCookies: Boolean = false,
        isStoryOrHighlight: Boolean = false
    ): RestrictionNotice? {
        if (rawError.isNullOrBlank()) return null
        val err = rawError.lowercase()

        if (LIVE_KEYWORDS.any { it in err }) {
            return RestrictionNotice(
                type = RestrictionType.LIVE_STREAM,
                title = "Active Live Stream / Premiere",
                message = "Ongoing live streams and upcoming premieres don't have a finished file yet. Wait until the broadcast ends, then download the replay.",
                platform = platform,
                usedSavedCookies = usedSavedCookies
            )
        }

        if (DRM_KEYWORDS.any { it in err }) {
            return RestrictionNotice(
                type = RestrictionType.DRM_OR_PAID,
                title = "DRM / Paid Content",
                message = "This media is encrypted with platform DRM or requires a movie rental/purchase that yt-dlp cannot decrypt.",
                platform = platform,
                usedSavedCookies = usedSavedCookies
            )
        }

        if (Regex("\\bmembers?[- ]only\\b").containsMatchIn(err) || MEMBERS_KEYWORDS.any { it in err }) {
            val msg = if (usedSavedCookies) {
                "Your signed-in ${platform.displayName} account does not have an active channel membership / Close Friends subscription for this content."
            } else {
                "This content is restricted to paid channel members or subscribers. Sign in locally with an account that owns membership to unlock it."
            }
            return RestrictionNotice(
                type = RestrictionType.MEMBERS_ONLY,
                title = "Members-Only / Subscription Content",
                message = msg,
                platform = platform,
                usedSavedCookies = usedSavedCookies
            )
        }

        if (isStoryOrHighlight && (!usedSavedCookies || "login" in err || "expired" in err || "empty" in err || "not available" in err)) {
            val msg = if (usedSavedCookies) {
                "Could not fetch this Instagram Story or Highlight. Either the 24-hour story expired, the account is private and not followed by you, or your IG session needs a fresh sign-in."
            } else {
                "Instagram requires a signed-in session to fetch Stories and Highlights. Sign in inside PulseTube (cookies stay strictly on your phone) and it will auto-retry."
            }
            return RestrictionNotice(
                type = if (usedSavedCookies) RestrictionType.COOKIE_EXPIRED else RestrictionType.STORY_OR_HIGHLIGHT_LOGIN,
                title = if (usedSavedCookies) "Story Expired or Session Needed" else "Instagram Sign-In Needed",
                message = msg,
                platform = MediaPlatform.INSTAGRAM,
                usedSavedCookies = usedSavedCookies
            )
        }

        if (PRIVATE_KEYWORDS.any { it in err }) {
            val msg = if (usedSavedCookies) {
                "This post or account is Private/Protected and your currently signed-in ${platform.displayName} account doesn't have permission to view it."
            } else {
                "This content is Private or Protected. Sign in locally inside PulseTube with an account that follows or owns access to unlock it."
            }
            return RestrictionNotice(
                type = RestrictionType.PRIVATE_OR_PROTECTED,
                title = "Private / Protected Media",
                message = msg,
                platform = platform,
                usedSavedCookies = usedSavedCookies
            )
        }

        if (AGE_KEYWORDS.any { it in err }) {
            val msg = if (usedSavedCookies) {
                "Age-restricted verification failed with your current ${platform.displayName} cookies. Try signing in again inside PulseTube."
            } else {
                "This media is Age-Restricted. Sign in locally with your ${platform.displayName} account inside PulseTube to verify age and download."
            }
            return RestrictionNotice(
                type = RestrictionType.AGE_RESTRICTED,
                title = "Age-Restricted Content",
                message = msg,
                platform = platform,
                usedSavedCookies = usedSavedCookies
            )
        }

        if (usedSavedCookies && COOKIE_EXPIRED_KEYWORDS.any { it in err }) {
            return RestrictionNotice(
                type = RestrictionType.COOKIE_EXPIRED,
                title = "${platform.displayName} Session Expired",
                message = "Your saved local ${platform.displayName} login cookies appear expired or challenged. Re-sign in once to refresh them.",
                platform = platform,
                usedSavedCookies = true
            )
        }

        if (BOT_CHECK_KEYWORDS.any { it in err } || (!usedSavedCookies && ("login" in err || "sign in" in err || "cookies" in err))) {
            return RestrictionNotice(
                type = RestrictionType.BOT_CHECK,
                title = "${platform.displayName} Sign-In Required",
                message = "${platform.displayName} asked to verify your session before serving this link. Sign in inside PulseTube (stored only on your device) to continue.",
                platform = platform,
                usedSavedCookies = usedSavedCookies
            )
        }

        if (UNAVAILABLE_KEYWORDS.any { it in err }) {
            return RestrictionNotice(
                type = RestrictionType.UNAVAILABLE_OR_COPYRIGHT,
                title = "Media Unavailable",
                message = "This video or post was deleted, blocked in your region, or removed for copyright.",
                platform = platform,
                usedSavedCookies = usedSavedCookies
            )
        }

        return null
    }
}
