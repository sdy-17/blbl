package blbl.cat3399.feature.live

import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveRecoveryTest {
    private fun lines(vararg urls: String) = urls.mapIndexed { index, url -> BiliApi.LivePlayLine(index + 1, url) }

    @Test fun retriesAreBoundedUntilStablePlaybackOrAManualReset() {
        val budget = LiveRetryBudget()
        val delays = (1..4).map {
            budget.onPlayingChanged(true, it * 50_000L)
            budget.nextDelaySeconds(it * 50_000L + 29_999)
        }
        assertEquals(listOf(1, 2, 4, 8), delays)
        assertNull(budget.nextDelaySeconds(300_000L))
        budget.onPlayingChanged(true, 400_000L)
        budget.onPlayingChanged(false, 430_000L)
        assertEquals(1, budget.nextDelaySeconds(430_000L))
        budget.reset()
        assertEquals(1, budget.nextDelaySeconds(430_001L))
    }

    @Test fun onlyTransientApiFailuresScheduleAnotherRequest() {
        assertTrue(isTransientLiveRequestFailure(SocketTimeoutException()))
        assertTrue(isTransientLiveRequestFailure(IOException("HTTP 503")))
        assertTrue(isTransientLiveRequestFailure(IOException("HTTP 408")))
        for (status in listOf(400, 401, 403, 404, 412, 429)) {
            assertFalse(isTransientLiveRequestFailure(IOException("HTTP $status")))
        }
        assertFalse(isTransientLiveRequestFailure(BiliApiException(-403, "无权访问")))
        assertFalse(isTransientLiveRequestFailure(IllegalStateException("未开播")))
    }

    @Test fun lineReuseRequiresTheSameRoomRequestedQualityAndBitrateWithinThirtySeconds() {
        val play = BiliApi.LivePlayUrl(150, listOf(150), emptyMap(), lines("a", "b"))
        val catalog = LiveLineCatalog(1L, 10_000, true, 50L, play)
        assertTrue(catalog.canReuse(1L, 10_000, true, 30_049L))
        assertFalse(catalog.canReuse(1L, 10_000, true, 30_050L))
        assertFalse(catalog.canReuse(2L, 10_000, true, 56L))
        assertFalse(catalog.canReuse(1L, 150, true, 56L))
        assertFalse(catalog.canReuse(1L, 10_000, false, 56L))
        assertFalse(catalog.canReuse(1L, 10_000, true, 49L))
    }

    @Test fun lineRotationPrefersSignedFallbackWithoutCyclingBackToFailedOrigins() {
        val mixed = lines("a", "b", "c", "d?token", "e?token")
        assertEquals(1, nextLiveLineIndex(mixed, 0, false))
        assertEquals(3, nextLiveLineIndex(mixed, 1, true))
        assertEquals(4, nextLiveLineIndex(mixed, 3, true))
        assertEquals(3, nextLiveLineIndex(mixed, 4, false))
        assertEquals(0, nextLiveLineIndex(lines("a", "b"), 1, false))
        assertNull(nextLiveLineIndex(lines("a", "b?token"), 1, true))
        assertNull(nextLiveLineIndex(lines("a"), 0, false))
        assertNull(nextLiveLineIndex(emptyList(), 0, false))
        assertNull(nextLiveLineIndex(mixed, 8, false))
    }

    @Test fun immediateRetryOrRoomChangeSupersedesTheCountdown() = runTest {
        val requests = LivePlaybackRequests()
        val calls = mutableListOf<String>()
        requests.retryAfter(this, 4, { true }, { calls.add("wait $it") }) { calls.add("old") }
        advanceTimeBy(1_500)
        requests.launchLatest(this) { current -> if (current()) calls.add("new") }
        advanceUntilIdle()
        assertEquals(listOf("wait 4", "wait 3", "new"), calls)
        assertFalse(requests.loading)
    }

    @Test fun pauseOrBackgroundBlocksLateRetryAndACompletedCountdownFiresOnce() = runTest {
        val requests = LivePlaybackRequests()
        var allowed = true
        var count = 0
        requests.retryAfter(this, 1, { allowed }, {}) { count++ }
        runCurrent()
        allowed = false
        advanceUntilIdle()
        assertEquals(0, count)
        allowed = true
        requests.retryAfter(this, 1, { allowed }, {}) { count++ }
        runCurrent()
        requests.cancel()
        advanceUntilIdle()
        assertEquals(0, count)
        requests.retryAfter(this, 1, { allowed }, {}) {
            requests.launchLatest(this) { current -> if (current()) count++ }
        }
        advanceUntilIdle()
        assertEquals(1, count)
        assertFalse(requests.loading)
    }
}
