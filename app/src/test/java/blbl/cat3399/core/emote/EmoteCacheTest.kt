package blbl.cat3399.core.emote

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class EmoteCacheTest {
    @Test
    fun freshDiskSkipsNetworkUntilExactExpiry() = runTest {
        var now = 100_000L
        val gate = EmotePanelRefresh { now }
        var reads = 0
        var calls = 0
        suspend fun warmup() = gate.warmup({ reads++; 100_000L }, { calls++; now })
        warmup()
        now += 86_399L
        warmup()
        assertEquals(0, calls)
        now++
        warmup()
        warmup()
        assertEquals(1, reads)
        assertEquals(1, calls)
    }

    @Test
    fun overlappingWarmupsUseOneNetworkRequestAfterDiskRead() = runTest {
        val gate = EmotePanelRefresh { 200_000L }
        val events = mutableListOf<String>()
        List(20) {
            async {
                gate.warmup(
                    readDisk = { events.add("disk"); 1L },
                    request = { events.add("request"); delay(10); 200_000L },
                )
            }
        }.awaitAll()
        assertEquals(listOf("disk", "request"), events)
    }

    @Test
    fun failedRefreshBacksOffThenRetriesAndToleratesClockRollback() = runTest {
        var now = 500L
        val gate = EmotePanelRefresh { now }
        var calls = 0
        suspend fun warmup() = gate.warmup({ null }) {
            if (++calls == 1) error("offline")
            now
        }
        assertTrue(runCatching { warmup() }.isFailure)
        now += 59
        warmup()
        assertEquals(1, calls)
        now++
        warmup()
        assertEquals(2, calls)
        now -= 100
        warmup()
        assertEquals(3, calls)
    }

    @Test
    fun prefetchHasNoWaitersAndVisibleLoadsJoinIt() {
        val requests = EmoteRequests<Int>()
        assertEquals(EmoteRequestResult.START, requests.enqueue("a", null, 0))
        repeat(5000) { assertEquals(EmoteRequestResult.JOINED, requests.enqueue("a", null, 0)) }
        val results = mutableListOf<Int?>()
        repeat(2) { assertEquals(EmoteRequestResult.JOINED, requests.enqueue("a", { results.add(it) }, 0)) }
        val callbacks = requests.finish("a", failed = false, nowMs = 1)
        assertEquals(2, callbacks.size)
        callbacks.forEach { it(7) }
        assertEquals(listOf(7, 7), results)
    }

    @Test
    fun queueReservesSpaceForVisibleEmotesAndThrottlesFailedPrefetch() {
        val requests = EmoteRequests<Int>()
        repeat(24) { assertEquals(EmoteRequestResult.START, requests.enqueue("p$it", null, 0)) }
        assertEquals(EmoteRequestResult.IMMEDIATE, requests.enqueue("full", null, 0))
        assertEquals(EmoteRequestResult.START, requests.enqueue("visible", {}, 0))
        requests.finish("visible", failed = true, nowMs = 1)
        requests.finish("p0", failed = false, nowMs = 1)
        assertEquals(EmoteRequestResult.IMMEDIATE, requests.enqueue("visible", null, 15_000))
        assertEquals(EmoteRequestResult.START, requests.enqueue("visible", null, 15_001))
    }

    @Test
    fun limitsScaleWithHeapWithoutIntegerOverflow() {
        val mib = 1024 * 1024
        assertEquals(mib / 2, emoteCacheBytes(1))
        assertEquals(2 * mib, emoteCacheBytes(64L * mib))
        assertEquals(8 * mib, emoteCacheBytes(Long.MAX_VALUE))
        assertEquals(mib / 4, emoteDownloadLimit(1))
        assertEquals(mib / 2, emoteDownloadLimit(64L * mib))
        assertEquals(2 * mib, emoteDownloadLimit(Long.MAX_VALUE))
    }
}
