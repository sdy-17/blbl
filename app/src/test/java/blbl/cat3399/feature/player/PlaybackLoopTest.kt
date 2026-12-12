package blbl.cat3399.feature.player

import android.view.KeyEvent
import androidx.media3.common.Player
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLoopTest {
    private fun selected() = PlaybackLoop().apply {
        assertTrue(markStart(2_000L, 8_000L))
        assertTrue(markEnd(6_000L, 8_000L))
    }

    @Test fun selectionAcceptsTheFirstAndLastFrameButRequiresOneSecond() {
        val loop = PlaybackLoop()
        assertFalse(loop.markEnd(2_000L, 8_000L))
        assertFalse(loop.markStart(-1L, 8_000L))
        assertFalse(loop.markStart(0L, -1L))
        assertFalse(loop.markStart(7_001L, 8_000L))
        assertTrue(loop.markStart(0L, 8_000L))
        assertFalse(loop.markEnd(999L, 8_000L))
        assertTrue(loop.markEnd(1_000L, 8_000L))
        assertTrue(loop.markEnd(8_000L, 8_000L))
        assertArrayEquals(floatArrayOf(0f, 1f), loop.marks(8_000L), 0f)
        assertTrue(loop.marks(0L).isEmpty())
    }

    @Test fun invalidEditsPreserveBothMarksAndRestartingAForgetsB() {
        val loop = selected()
        assertFalse(loop.markStart(8_000L, 8_000L))
        assertFalse(loop.markEnd(1_000L, 8_000L))
        assertFalse(loop.markEnd(8_001L, 8_000L))
        assertEquals("00:02 – 00:06", loop.status())
        assertArrayEquals(floatArrayOf(0.25f, 0.75f), loop.marks(8_000L), 0f)
        assertTrue(loop.markStart(7_000L, 8_000L))
        assertFalse(loop.active)
        assertNull(loop.endMs)
        assertTrue(loop.markEnd(8_000L, 8_000L))
        loop.clearEnd()
        assertArrayEquals(floatArrayOf(0.875f), loop.marks(8_000L), 0f)
        loop.clear()
        assertNull(loop.startMs)
        assertTrue(loop.marks(8_000L).isEmpty())
    }

    @Test fun onlyCommittedSeeksOutsideTheHalfOpenRangeLeaveTheLoop() {
        val loop = selected()
        assertTrue(loop.leavesRange(1_999L))
        assertFalse(loop.leavesRange(2_000L))
        assertFalse(loop.leavesRange(5_999L))
        assertTrue(loop.leavesRange(6_000L))
        assertNull(loop.jumpTarget(7_000L, 1L, playing = true, scrubbing = true, ended = false))
        assertTrue(loop.active)
        loop.clearEnd()
        assertFalse(loop.leavesRange(7_000L))
        assertNull(loop.jumpTarget(7_000L, 2L, playing = true, scrubbing = false, ended = false))
    }

    @Test fun reachingBSeeksOnceUntilTheEngineAcknowledgesOrTimesOut() {
        val loop = selected()
        assertNull(loop.jumpTarget(5_999L, 0L, true, false, false))
        assertEquals(2_000L, loop.jumpTarget(6_000L, 1L, true, false, false))
        assertNull(loop.jumpTarget(6_010L, 2L, true, false, true))
        loop.onSeekSettled(2_000L)
        assertEquals(2_000L, loop.jumpTarget(6_050L, 251L, true, false, false))
        assertNull(loop.jumpTarget(6_100L, 500L, true, false, false))
        assertEquals(2_000L, loop.jumpTarget(6_150L, 751L, true, false, false))
    }

    @Test fun endedWinsOverAnInaccuratePositionAndRespectsPauseAndScrubbing() {
        val loop = selected()
        assertNull(loop.jumpTarget(8_000L, 0L, playing = false, scrubbing = false, ended = true))
        assertNull(loop.jumpTarget(8_000L, 0L, playing = true, scrubbing = true, ended = true))
        assertEquals(2_000L, loop.jumpTarget(0L, 0L, playing = true, scrubbing = false, ended = true))
        loop.clear()
        assertNull(loop.jumpTarget(8_000L, 1L, true, false, true))
    }

    @Test fun pollingAdaptsToSpeedNearBWithoutSpinningWhenStalled() {
        val loop = selected()
        assertEquals(250L, loop.nextTickMs(2_000L, 2f))
        assertEquals(100L, loop.nextTickMs(5_800L, 2f))
        assertEquals(200L, loop.nextTickMs(5_900L, 0.5f))
        assertEquals(16L, loop.nextTickMs(5_999L, 4f))
        assertEquals(250L, loop.nextTickMs(6_000L, 2f))
        assertEquals(250L, loop.nextTickMs(5_800L, 0f))
        assertEquals(250L, loop.nextTickMs(5_800L, Float.NaN))
    }

    @Test fun episodeTimersEndTheLoopAndMinuteTimersPauseWithoutLosingIt() {
        val timer = PlaybackSleepTimer()
        val loop = selected()
        timer.set(SleepOption.MIN_15, 0L)
        assertFalse(loop.onTimerChanged(timer))
        assertTrue(timer.consumeIfDue(900_000L))
        assertNull(loop.jumpTarget(6_000L, 900_000L, !timer.paused, false, false))
        timer.onResume()
        assertEquals(2_000L, loop.jumpTarget(6_000L, 900_001L, !timer.paused, false, false))
        for (option in listOf(SleepOption.CURRENT, SleepOption.NEXT)) {
            timer.set(option, 0L)
            val active = selected()
            assertTrue(active.onTimerChanged(timer))
            assertNull(active.startMs)
            assertFalse(active.active)
        }
    }

    @Test fun eachMediaTimelineOwnsItsMarks() {
        val old = PlaybackTimeline()
        old.loop.markStart(0L, 8_000L)
        old.loop.markEnd(8_000L, 8_000L)
        val next = PlaybackTimeline()
        assertFalse(next.loop.active)
        assertTrue(next.loop.marks(8_000L).isEmpty())
        assertTrue(old.loop.active)
    }

    @Test fun pendingAndBufferingPlayRequestsCanBePaused() {
        assertTrue(showsPauseAction(true, false, Player.STATE_IDLE))
        assertFalse(showsPauseAction(false, true, Player.STATE_READY))
        assertTrue(showsPauseAction(null, true, Player.STATE_BUFFERING))
        assertFalse(showsPauseAction(null, false, Player.STATE_BUFFERING))
        assertTrue(showsPauseAction(null, true, Player.STATE_READY))
        assertFalse(showsPauseAction(null, true, Player.STATE_ENDED))
    }

    @Test fun separateMediaKeysDoNotRestartAnEndedTimerOrToggleOnRepeat() {
        val ended = showsPauseAction(null, true, Player.STATE_ENDED)
        assertFalse(shouldToggleMediaPlayback(KeyEvent.KEYCODE_MEDIA_PAUSE, 0, ended))
        assertTrue(shouldToggleMediaPlayback(KeyEvent.KEYCODE_MEDIA_PLAY, 0, ended))
        val buffering = showsPauseAction(null, true, Player.STATE_BUFFERING)
        assertFalse(shouldToggleMediaPlayback(KeyEvent.KEYCODE_MEDIA_PLAY, 0, buffering))
        assertTrue(shouldToggleMediaPlayback(KeyEvent.KEYCODE_MEDIA_PAUSE, 0, buffering))
        assertTrue(shouldToggleMediaPlayback(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0, ended))
        assertFalse(shouldToggleMediaPlayback(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 1, buffering))
        assertFalse(shouldToggleMediaPlayback(KeyEvent.KEYCODE_MEDIA_PLAY, 1, ended))
    }

    @Test fun delayedAutoNextCannotInterruptALoopOrRestartButManualNextStillWorks() {
        assertFalse(canApplyNextPlaybackResult(userInitiated = false, resumed = true, ended = true, blocked = true))
        assertFalse(canApplyNextPlaybackResult(userInitiated = false, resumed = true, ended = false, blocked = false))
        assertFalse(canApplyNextPlaybackResult(userInitiated = true, resumed = false, ended = true, blocked = false))
        assertFalse(canApplyNextPlaybackResult(userInitiated = false, resumed = false, ended = true, blocked = false))
        assertTrue(canApplyNextPlaybackResult(userInitiated = true, resumed = true, ended = false, blocked = true))
        assertTrue(canApplyNextPlaybackResult(userInitiated = false, resumed = true, ended = true, blocked = false))
    }
}
