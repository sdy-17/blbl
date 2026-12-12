package blbl.cat3399.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSleepTimerTest {
    private val timer = PlaybackSleepTimer()

    @Test fun currentEpisodeSuppressesPreviewAndStopsOnceEvenWithRepeatedEndEvents() {
        timer.set(SleepOption.CURRENT, 5L)
        assertTrue(timer.blocksNext)
        assertTrue(timer.overridesRepeat)
        assertFalse(timer.consumeIfDue(10_000L))
        assertTrue(timer.consumeIfDue(10_001L, ended = true))
        assertTrue(timer.paused)
        assertFalse(timer.consumeIfDue(10_002L, ended = true))
        assertEquals(1L, timer.pauseCount)
        assertEquals(SleepOption.OFF, timer.option)
        timer.onResume()
        assertFalse(timer.blocksNext)
        assertFalse(timer.overridesRepeat)
    }

    @Test fun oneMoreCountsMediaTransitionsInsteadOfPreviewOrOutroBoundaries() {
        timer.set(SleepOption.NEXT, 0L)
        assertFalse(timer.blocksNext)
        assertTrue(timer.overridesRepeat)
        repeat(3) { assertFalse(timer.consumeIfDue(50L, ended = true, hasNext = true)) }
        timer.onNewMedia()
        assertEquals(SleepOption.CURRENT, timer.option)
        assertTrue(timer.blocksNext)
        assertTrue(timer.consumeIfDue(100L, ended = true))
    }

    @Test fun oneMoreAtEndOfListStopsInsteadOfFollowingRecommendations() {
        timer.set(SleepOption.NEXT, 0L)
        assertTrue(timer.consumeIfDue(5L, ended = true, hasNext = false))
        assertTrue(timer.paused)
        timer.onNewMedia()
        assertFalse(timer.blocksNext)
    }

    @Test fun minuteDeadlinesSurviveMediaChangesAndExpireExactlyOnce() {
        val options = SleepOption.entries.filter { it.minutes > 0 }
        assertEquals(listOf(15, 30, 60, 90), options.map { it.minutes })
        options.forEach { option ->
            timer.set(option, 123L)
            val due = 123L + option.minutes * 60_000L
            assertFalse(timer.consumeIfDue(due - 1L, ended = true))
            timer.onNewMedia()
            assertEquals(1L, timer.remainingMs(due - 1L))
            assertEquals("剩余 1 分钟", timer.status(due - 1L))
            assertTrue(timer.consumeIfDue(due))
            assertFalse(timer.consumeIfDue(due + 1L))
            assertTrue(timer.blocksNext)
        }
    }

    @Test fun cancellationAndReplacementDiscardOldDeadline() {
        timer.set(SleepOption.MIN_15, 0L)
        timer.set(SleepOption.MIN_90, 100L)
        assertFalse(timer.consumeIfDue(900_000L))
        timer.set(SleepOption.OFF, 900_001L)
        assertEquals("关", timer.status(900_001L))
        assertFalse(timer.consumeIfDue(9_000_000L, ended = true))
    }
}
