package blbl.cat3399.feature.player

import blbl.cat3399.core.model.Danmaku
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTimelineTest {
    private fun at(vararg times: Int) = times.map { Danmaku(it, 1, "测试", 0, 25, 1) }

    @Test fun bucketsUseAbsoluteTimesAndExcludeTheEndOfTheVideo() {
        val items = at(-1, 0, 249, 250, 500, 750, 999, 1_000, 1_001)
        assertArrayEquals(intArrayOf(2, 1, 1, 2), heatCounts(1_000L, items, 4))
        assertArrayEquals(intArrayOf(0, 0, 0, 1), heatCounts(100_000_000L, at(99_999_999), 4))
    }

    @Test fun unavailableDurationOrEmptyInputHasNoHeat() {
        assertArrayEquals(IntArray(3), heatCounts(0L, at(0), 3))
        assertArrayEquals(IntArray(3), heatCounts(-1L, at(0), 3))
        assertArrayEquals(IntArray(3), heatCounts(1_000L, emptyList(), 3))
        assertArrayEquals(IntArray(0), heatCounts(1_000L, at(0), 0))
    }

    @Test fun reloadingASegmentDoesNotDoubleCountAndUnknownDurationCanBeRetried() = runTest {
        val heat = PlaybackHeat(2, StandardTestDispatcher(testScheduler))
        assertFalse(heat.include(1, 0L, at(0)))
        assertTrue(heat.include(1, 1_000L, at(0)))
        assertFalse(heat.include(1, 1_000L, at(0)))
        assertTrue(heat.include(2, 1_000L, at(500, 501, 502, 503)))
        assertArrayEquals(floatArrayOf(0.5f, 1f), heat.values, 0.0001f)
    }

    @Test fun aShieldChangeDiscardsOldCountsIncludingWorkStillInFlight() = runTest {
        val heat = PlaybackHeat(2, StandardTestDispatcher(testScheduler))
        assertTrue(heat.include(1, 1_000L, at(0, 1, 2)))
        val old = async(start = CoroutineStart.UNDISPATCHED) { heat.include(2, 1_000L, at(3)) }
        heat.reset()
        assertFalse(old.await())
        assertTrue(heat.values.isEmpty())
        assertFalse(heat.include(1, 1_000L, emptyList()))
        assertTrue(heat.include(2, 1_000L, at(600, 601, 602)))
        assertArrayEquals(floatArrayOf(0f, 1f), heat.values, 0.0001f)
    }

    @Test fun explicitZeroStillOverridesResumeAndNearEndTimestampsAreKept() {
        for (position in listOf(0L, 1_000L, 59_999L)) {
            val request = PlaybackStartRequest(explicitMs = position, historyMs = 30_000L)
            assertEquals(InitialResumePosition(position, "explicit"), request.requestedPosition(60_000L))
        }
    }

    @Test fun explicitAtOrBeyondDurationRestartsWithoutFallingBackToHistory() {
        for (position in listOf(60_000L, 120_000L, Long.MAX_VALUE)) {
            val request = PlaybackStartRequest(explicitMs = position, historyMs = 30_000L)
            assertEquals(InitialResumePosition(0L, "explicit"), request.requestedPosition(60_000L))
        }
    }

    @Test fun unknownDurationKeepsAnExplicitPositionAndNegativeMeansAbsent() {
        val request = PlaybackStartRequest(explicitMs = 42_000L)
        assertEquals(42_000L, request.requestedPosition(null)?.positionMs)
        assertEquals(42_000L, request.requestedPosition(0L)?.positionMs)
        assertNull(PlaybackStartRequest(explicitMs = -1L).requestedPosition(60_000L))
    }

    @Test fun engineSwitchTakesPrecedenceEvenWhenPausedAtZero() {
        val request = PlaybackStartRequest(engineSwitchMs = 0L, explicitMs = 30_000L, playWhenReady = false)
        assertEquals(InitialResumePosition(0L, "engine_switch"), request.requestedPosition(60_000L))
        assertFalse(request.playWhenReady)
    }

    @Test fun historyIsScopedToTheMatchingRequestAndEpisode() {
        val request = PlaybackStartRequest(historyMs = 30_000L)
        assertNull(request.requestedPosition(60_000L))
        assertEquals(30_000L, request.historyCandidate(11L, 22L, 11L, 22L)?.rawTime)
        assertNull(request.historyCandidate(11L, 23L, 11L, 22L))
        assertNull(request.historyCandidate(12L, 22L, 11L, 22L))
        assertNull(PlaybackStartRequest().historyCandidate(11L, 22L, null, null))
    }
}
