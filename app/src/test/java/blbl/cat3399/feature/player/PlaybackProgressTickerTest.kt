package blbl.cat3399.feature.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressTickerTest {
    @Test fun pausedBufferingRefreshesAtOneSecondAndPlaybackKeepsTheLoopDeadline() = runTest {
        val ticker = PlaybackProgressTicker()
        val ticks = mutableListOf<Long>()
        launch {
            for (paused in listOf(true, true, false)) {
                ticker.waitForNextTick(16, paused)
                ticks.add(testScheduler.currentTime)
            }
        }
        advanceTimeBy(2_017)
        assertEquals(listOf(1_000L, 2_000L, 2_016L), ticks)
    }

    @Test fun seekOrResumeWakesAPausedPollAndBurstsCoalesce() = runTest {
        val ticker = PlaybackProgressTicker()
        var ticks = 0
        launch {
            repeat(2) {
                ticker.waitForNextTick(250L, true)
                ticks++
            }
        }
        advanceTimeBy(200)
        ticker.changed()
        runCurrent()
        assertEquals(1, ticks)
        advanceTimeBy(999)
        assertEquals(1, ticks)
        ticker.changed()
        runCurrent()
        assertEquals(2, ticks)
        repeat(50) { ticker.changed() }
        launch {
            repeat(2) {
                ticker.waitForNextTick(250L, true)
                ticks++
            }
        }
        runCurrent()
        assertEquals(3, ticks)
        advanceTimeBy(1_001)
        assertEquals(4, ticks)
    }
}
