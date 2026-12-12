package blbl.cat3399.feature.player

import androidx.media3.common.Player
import blbl.cat3399.core.api.BiliApiException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackStreamGateTest {
    @Test fun automaticRequestWhileStoppedOnlyFetchesOnceOnReturn() = runTest {
        val gate = PlaybackStreamGate()
        val events = mutableListOf<String>()
        gate.stop()
        launch {
            val source = gate.load(automatic = true) { events += "fetch"; "video" }
            events += "prepare $source"
        }
        advanceUntilIdle()
        assertTrue(events.isEmpty())
        gate.start()
        gate.start()
        advanceUntilIdle()
        assertEquals(listOf("fetch", "prepare video"), events)
    }

    @Test fun inFlightRefreshCommitsOnlyAfterRestoringTheLatestPositionAndIntent() = runTest {
        val gate = PlaybackStreamGate()
        val applied = mutableListOf<Pair<Long, Boolean>>()
        var position = 0L
        var play = false
        launch {
            gate.load(automatic = false) { delay(100) }
            applied += position to play
        }
        runCurrent()
        gate.stop()
        advanceUntilIdle()
        assertTrue(applied.isEmpty())
        position = 53_000L
        play = true
        gate.start()
        advanceUntilIdle()
        assertEquals(listOf(53_000L to true), applied)
    }

    @Test fun changingMediaAndExitCancelBothStartupAndRefreshWaiters() = runTest {
        val gate = PlaybackStreamGate()
        val reload = StreamReloadCoordinator()
        val commits = mutableListOf<String>()
        gate.stop()
        val startup = launch {
            gate.awaitStart()
            commits += "old startup"
        }
        reload.replace(this) { commits += gate.load(automatic = true) { "old refresh" } }
        runCurrent()
        startup.cancel()
        reload.cancel()
        launch {
            gate.awaitStart()
            commits += "new startup"
        }
        runCurrent()
        assertTrue(commits.isEmpty())
        gate.start()
        advanceUntilIdle()
        assertEquals(listOf("new startup"), commits)
    }

    @Test fun scheduledRefreshYieldsToLatestQualitySelection() = runTest {
        val reload = StreamReloadCoordinator()
        val events = mutableListOf<String>()
        reload.replace(this) { delay(500); events += "old quality" }
        launch {
            reload.awaitIdle()
            events += "timer"
        }
        runCurrent()
        reload.replace(this) { delay(500); events += "latest quality" }
        advanceUntilIdle()
        assertEquals(listOf("latest quality", "timer"), events)
    }

    @Test fun onlyScheduledTransientFailuresRetryOnceAndWaitForForeground() = runTest {
        val gate = PlaybackStreamGate()
        var attempts = 0
        launch {
            val failure = runCatching {
                gate.load(automatic = true) {
                    attempts++
                    throw SocketTimeoutException()
                }
            }.exceptionOrNull()
            assertTrue(failure is SocketTimeoutException)
        }
        runCurrent()
        gate.stop()
        advanceUntilIdle()
        assertEquals(1, attempts)
        gate.start()
        advanceUntilIdle()
        assertEquals(2, attempts)
        runCatching { gate.load(automatic = false) { attempts++; throw SocketTimeoutException() } }
        runCatching { gate.load(automatic = true) { attempts++; throw BiliApiException(-352, "blocked") } }
        assertEquals(4, attempts)
    }

    @Test fun playButtonCanPauseDuringRecoveryAndRetryAfterFailure() {
        assertTrue(showsPauseAction(null, true, Player.STATE_IDLE, reloading = true))
        assertFalse(showsPauseAction(null, false, Player.STATE_IDLE, reloading = true))
        assertFalse(showsPauseAction(null, true, Player.STATE_IDLE, reloading = false))
        assertFalse(showsPauseAction(false, true, Player.STATE_IDLE, reloading = true))
    }
}
