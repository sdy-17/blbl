package blbl.cat3399.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionStateTest {
    private val marks = SavedPlaybackLoop("BV1", 14L, 21L, 30L, 1_000L, 5_000L)
    private val loop = PlaybackLoop()
    private val timer = PlaybackSleepTimer()

    @Test fun restoredMarksRequireTheSameVideoEpisodeAndPart() {
        assertFalse(marks.restore(loop, "BV2", 14L, 21L, 30L, 5_000L))
        assertFalse(marks.restore(loop, "BV1", 15L, 21L, 30L, 5_000L))
        assertFalse(marks.restore(loop, "BV1", 14L, 22L, 30L, 5_000L))
        assertFalse(marks.restore(loop, "BV1", 14L, 21L, 31L, 5_000L))
        assertFalse(marks.restore(loop, "BV1", 14L, 21L, null, 5_000L))
        assertFalse(marks.restore(loop, "", null, 21L, 30L, 5_000L))
        assertNull(loop.startMs)
        assertTrue(marks.restore(loop, "BV1", 14L, 21L, 30L, 5_000L))
        assertEquals(1_000L, loop.startMs)
        assertEquals(5_000L, loop.endMs)
        assertNull(PlaybackStartRequest().restored)
    }

    @Test fun playbackWithOnlyAidCanRestoreAnUnfinishedSelection() {
        val pending = marks.copy(bvid = "", epId = null, endMs = null)
        assertTrue(pending.restore(loop, "BV1", 14L, 21L, null, 6_000L))
        assertEquals(1_000L, loop.startMs)
        assertFalse(loop.active)
    }

    @Test fun shortenedOrUnavailableMediaDoesNotLeaveInvalidMarks() {
        assertFalse(marks.restore(loop, "BV1", 14L, 21L, 30L, null))
        assertFalse(marks.restore(loop, "BV1", 14L, 21L, 30L, 4_000L))
        assertFalse(marks.copy(endMs = 1_100L).restore(loop, "BV1", 14L, 21L, 30L, 5_000L))
        assertNull(loop.startMs)
        assertNull(loop.endMs)
    }

    @Test fun restoringTheSameEpisodeDoesNotSpendTheOneMoreEpisodeBudget() {
        timer.startMedia(PlaybackSessionState(SleepOption.NEXT, 0L, false, null))
        assertEquals(SleepOption.NEXT, timer.option)
        assertFalse(timer.consumeIfDue(10L, ended = true))
        timer.startMedia(null)
        assertEquals(SleepOption.CURRENT, timer.option)
        assertTrue(timer.consumeIfDue(20L, ended = true))
    }

    @Test fun recreationKeepsTheOriginalDeadlineAndAnAlreadyExpiredPause() {
        timer.startMedia(PlaybackSessionState(SleepOption.MIN_15, 900_123L, false, marks))
        assertEquals(1L, timer.remainingMs(900_122L))
        assertTrue(timer.consumeIfDue(900_124L))
        val restored = PlaybackSleepTimer()
        restored.startMedia(PlaybackSessionState(timer.option, timer.deadlineMs, timer.paused, marks))
        assertTrue(restored.paused)
        assertTrue(restored.blocksNext)
        assertFalse(restored.consumeIfDue(910_000L))
        restored.onResume()
        assertFalse(restored.blocksNext)
    }
}
