package blbl.cat3399.feature.video

import blbl.cat3399.core.api.video.VideoPlayResume
import blbl.cat3399.core.api.video.VideoResumeTimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoDetailPlaybackTest {
    private val playback = VideoDetailPlayback(durationMs = 120_000L)
    private val resume = VideoPlayResume(30L, VideoResumeTimeUnit.SECONDS, 17L)

    @Test
    fun cardProgressIsScopedToTheSignedInProfileAndUsesSeconds() {
        val card = VideoDetailCardProgress("profile-a", 17L, 24L)
        assertNull(card.forProfile("profile-b"))
        assertNull(card.copy(owner = "guest").forProfile("guest"))
        assertNull(card.copy(seconds = 4L).forProfile("profile-a"))
        assertNull(card.copy(seconds = Long.MAX_VALUE).forProfile("profile-a"))
        val fallback = card.forProfile("profile-a")
        assertEquals(24_000L, playback.withHistory(17L, true, null, fallback).positionMs)
        assertNull(playback.withHistory(18L, true, null, fallback).positionMs)
        assertNull(playback.withHistory(18L, false, null, fallback).positionMs)
    }

    @Test
    fun fallbackNeedsPartIdentityAndRespectsTheEndThreshold() {
        val unspecified = VideoDetailCardProgress("profile-a", null, 33L)
        val fallback = unspecified.forProfile("profile-a")
        assertNull(playback.withHistory(17L, true, null, fallback).positionMs)
        assertEquals(33_000L, playback.withHistory(17L, false, null, fallback).positionMs)
        val almostDone = unspecified.copy(cid = 17L, seconds = 110L).forProfile("profile-a")
        assertNull(playback.withHistory(17L, true, null, almostDone).positionMs)
    }

    @Test
    fun onlyMatchingServerHistorySupersedesTheListingEvenIfUserFinished() {
        val fallback = VideoDetailCardProgress("profile-a", 17L, 27L).forProfile("profile-a")
        val first = playback.withHistory(17L, true, null, fallback)
        assertEquals(27_000L, first.withHistory(17L, true, resume.copy(lastCid = 18L), fallback).positionMs)
        assertEquals(30_000L, first.withHistory(17L, true, resume, fallback).positionMs)
        assertNull(first.withHistory(17L, true, resume.copy(rawTime = 119L), fallback).positionMs)
        assertNull(first.withHistory(17L, true, null).positionMs)
    }

    @Test
    fun normalizesUnitsAndShowsTheCurrentPartOnly() {
        val seconds = playback.withHistory(17L, true, resume)
        val millis = playback.withHistory(17L, true, VideoPlayResume(30_000L, VideoResumeTimeUnit.MILLIS, 17L))
        assertEquals(seconds, millis)
        assertEquals(30_000L, seconds.positionMs)
        assertEquals(250, seconds.progressPermille)
        assertNull(seconds.withHistory(18L, false, resume).positionMs)
        assertNull(seconds.withHistory(18L, true, resume).progressPermille)
        assertNull(seconds.withHistory(17L, false, null).positionMs)
    }

    @Test
    fun requiresExplicitCidForMultipartVideos() {
        val withoutCid = resume.copy(lastCid = null)
        assertNull(playback.withHistory(17L, true, withoutCid).positionMs)
        assertEquals(30_000L, playback.withHistory(17L, false, withoutCid).positionMs)
        assertNull(playback.withHistory(-1L, false, withoutCid).positionMs)
    }

    @Test
    fun hidesTrivialAndAlmostCompleteProgress() {
        assertNull(playback.withHistory(17L, false, resume.copy(rawTime = 4L)).positionMs)
        assertNull(playback.withHistory(17L, false, resume.copy(rawTime = 110L)).positionMs)
        assertNull(playback.withHistory(17L, false, resume.copy(rawTime = 130L)).positionMs)
        val unknownDuration = VideoDetailPlayback().withHistory(17L, false, resume)
        assertEquals(30_000L, unknownDuration.positionMs)
        assertNull(unknownDuration.progressPermille)
    }
}
