package blbl.cat3399.core.net

import blbl.cat3399.core.image.imageDownloadLimit
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ResourceLimitsTest {
    @Test
    fun chunkedAndDeclaredBodiesCannotExceedLimit() {
        val body = Buffer().writeUtf8("1234").asResponseBody()
        assertEquals("1234", body.readLimited(4).decodeToString())
        for (length in listOf(-1L, 3L, 5L)) {
            val source = Buffer().writeUtf8("12345")
            assertThrows(IOException::class.java) {
                source.asResponseBody(contentLength = length).readLimited(4)
            }
        }
        assertThrows(IOException::class.java) {
            Buffer().writeUtf8("123").asResponseBody(contentLength = 4).readLimited(4)
        }
    }

    @Test
    fun imageLimitScalesWithinBounds() {
        val mib = 1024 * 1024
        assertEquals(2 * mib, imageDownloadLimit(32L * mib))
        assertEquals(8 * mib, imageDownloadLimit(256L * mib))
        assertEquals(12 * mib, imageDownloadLimit(1024L * mib))
    }

    @Test
    fun concurrentCacheMissesUseOneRequestAndRespectClockChanges() = runTest {
        var now = 500L
        val cache = MetadataCache<Int>(30) { now }
        var calls = 0
        val results = List(20) { async { cache.get { delay(100); ++calls } } }.awaitAll()
        assertEquals(List(20) { 1 }, results)
        now += 29
        assertEquals(1, cache.get { ++calls })
        now++
        assertEquals(2, cache.get { ++calls })
        now -= 100
        assertEquals(3, cache.get { ++calls })
    }

    @Test
    fun cancelledOrFailedOwnerDoesNotPoisonCache() = runTest {
        val cache = MetadataCache<Int>(30)
        val started = CompletableDeferred<Unit>()
        val owner = async { cache.get { started.complete(Unit); delay(5000); -1 } }
        started.await()
        owner.cancelAndJoin()
        assertTrue(runCatching { cache.get { throw IOException() } }.isFailure)
        assertEquals(42, cache.get { 42 })
    }
}
