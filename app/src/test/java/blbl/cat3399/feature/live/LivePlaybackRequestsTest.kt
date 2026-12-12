package blbl.cat3399.feature.live

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LivePlaybackRequestsTest {
    @Test fun staleResultCannotReplaceNewSelectionOrResumeAfterStop() = runTest {
        val requests = LivePlaybackRequests()
        val applied = mutableListOf<String>()
        fun load(key: String, delayMs: Long) {
            requests.launchLatest(this) { current ->
                withContext(NonCancellable) {
                    delay(delayMs)
                    if (current()) applied.add(key)
                }
            }
        }
        load("old", 100L)
        runCurrent()
        assertTrue(requests.loading)
        load("selected", 5L)
        advanceUntilIdle()
        load("stopped", 100L)
        runCurrent()
        requests.cancel()
        advanceUntilIdle()
        assertFalse(requests.loading)
        assertEquals(listOf("selected"), applied)
    }

    @Test fun duplicateStormBecomesOneBatchAndShowsCountOnlyWhenEnabled() = runTest {
        for (merge in listOf(false, true)) {
            val batches = LiveDanmakuBatches(intervalMs = 50, merge = merge)
            val sent = mutableListOf<List<String>>()
            val consumer = launch {
                batches.consume({ 500 }) { sent.add(it.map { item -> item.text }) }
            }
            repeat(100) { batches.offer(LiveMessageClient.LiveDanmakuEvent("加油", 0xFFFFFF)) }
            advanceUntilIdle()
            assertEquals(1, sent.size)
            assertEquals(if (merge) listOf("加油 ×100") else List(100) { "加油" }, sent.single())
            consumer.cancel()
        }
    }

    @Test fun overflowKeepsLatestEventsAndCancelDropsPendingItems() = runTest {
        val batches = LiveDanmakuBatches(intervalMs = 50, merge = false)
        val sent = mutableListOf<String>()
        repeat(500) { batches.offer(LiveMessageClient.LiveDanmakuEvent(it.toString(), 0)) }
        val consumer = launch { batches.consume({ 1 }) { sent.addAll(it.map { item -> item.text }) } }
        advanceUntilIdle()
        assertEquals((244..499).map { it.toString() }, sent)
        batches.offer(LiveMessageClient.LiveDanmakuEvent("late", 0))
        runCurrent()
        consumer.cancel()
        advanceUntilIdle()
        assertEquals("499", sent.last())
    }
}
