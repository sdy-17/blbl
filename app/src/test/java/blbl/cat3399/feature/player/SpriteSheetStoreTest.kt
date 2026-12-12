package blbl.cat3399.feature.player

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpriteSheetStoreTest {
    @Test fun scrubberMatchesNearestFrameWhenTimestampsRepeatOrAreEquidistant() {
        val times = listOf(1, 1, 3, 7, 10, 10, 14, 14)
        for (second in -2..18) {
            val expected = times.indices.minBy { kotlin.math.abs(times[it] - second) }
            assertEquals(expected, closestPreviewIndex(times, second))
        }
        assertEquals(0, closestPreviewIndex(emptyList(), 0))
    }

    @Test fun onlyFetchRequestedSheetsAndShareRapidSeekRequests() = runTest {
        val requests = mutableListOf<String>()
        val cache = SpriteSheetStore(16, StandardTestDispatcher(testScheduler)) {
            requests.add(it)
            byteArrayOf(1, 2, 3)
        }
        assertTrue(requests.isEmpty())
        val frames = List(20) { async { cache.load("middle") } }.awaitAll()
        assertTrue(frames.all { it === frames.first() })
        cache.load("middle")
        assertEquals(listOf("middle"), requests)
        cache.close()
    }

    @Test fun cancellingOneSeekDoesNotCancelTheNextOneInTheSameSheet() = runTest {
        var loads = 0
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val cache = SpriteSheetStore(16, StandardTestDispatcher(testScheduler)) {
            loads++
            started.complete(Unit)
            gate.await()
            byteArrayOf(42)
        }
        val first = async { cache.load("one") }
        started.await()
        first.cancel()
        val second = async { cache.load("one") }
        gate.complete(Unit)
        assertEquals(42, second.await().single().toInt())
        assertEquals(1, loads)
        cache.close()
    }

    @Test fun retainsRecentSheetsWithinByteAndEntryLimits() = runTest {
        val requests = mutableListOf<String>()
        val cache = SpriteSheetStore(8, StandardTestDispatcher(testScheduler)) {
            requests.add(it)
            ByteArray(if (it == "big") 8 else 2)
        }
        listOf("a","b","c","a","d","a","b","big","a").forEach { cache.load(it) }
        assertEquals(listOf("a","b","c","d","b","big","a"), requests)
        cache.close()
    }

    @Test fun invalidAndFailedResponsesDoNotPoisonCache() = runTest {
        var loads = 0
        val cache = SpriteSheetStore(4, StandardTestDispatcher(testScheduler)) {
            when (++loads) {
                1 -> throw IOException()
                2 -> ByteArray(0)
                3 -> ByteArray(5)
                else -> ByteArray(4)
            }
        }
        repeat(3) { assertTrue(runCatching { cache.load("a") }.exceptionOrNull() is IOException) }
        assertEquals(4, cache.load("a").size)
        cache.close()
        assertTrue(runCatching { cache.load("a") }.exceptionOrNull() is CancellationException)
    }

    @Test fun leavingMediaCancelsDownloadsAndDiscardsStaleSeeks() = runTest {
        val gate = CompletableDeferred<Unit>()
        val cache = SpriteSheetStore(8, StandardTestDispatcher(testScheduler)) {
            gate.await()
            ByteArray(1)
        }
        val jobs = (1..3).map { async { cache.load("$it") } }
        yield()
        jobs.first().join()
        assertTrue(jobs.first().isCancelled)
        assertTrue(jobs.last().isActive)
        cache.close()
        jobs.forEach { it.join() }
        assertTrue(jobs.all { it.isCancelled })
    }
}
