package blbl.cat3399.core.net

import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpCancellationTest {
    private class FakeCall : Call {
        private lateinit var callback: Callback
        var closed = false
        var cancelled = false
        override fun cancel() { cancelled = true }
        override fun clone(): Call = FakeCall()
        override fun enqueue(responseCallback: Callback) { callback = responseCallback }
        override fun isExecuted() = ::callback.isInitialized
        override fun isCanceled() = cancelled
        override fun execute(): Response = error("Async only")
        override fun request() = Request.Builder().url("https://example.invalid/").build()
        override fun timeout() = Timeout.NONE

        fun complete() {
            val body = object : ResponseBody() {
                private val buffer = Buffer().writeUtf8("test")
                override fun contentLength() = 4L
                override fun contentType() = null
                override fun source() = buffer
                override fun close() { closed = true }
            }
            val response = Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("ok").body(body).build()
            callback.onResponse(this, response)
        }
    }

    @Test fun lateHeadersAfterCancellationSkipReaderAndCloseBody() = runTest {
        val call = FakeCall()
        var read = false
        val work = async(start = CoroutineStart.UNDISPATCHED) { call.awaitBody { read = true } }
        work.cancel()
        call.complete()
        assertTrue(call.cancelled && call.closed)
        assertFalse(read)
    }

    @Test fun cancellationWhileConsumingBodyStillCancelsUnderlyingCall() = runTest {
        val call = FakeCall()
        val work = async(start = CoroutineStart.UNDISPATCHED) {
            val reader = this
            call.awaitBody {
                reader.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
                assertTrue(call.cancelled)
                7
            }
        }
        call.complete()
        work.join()
        assertTrue(work.isCancelled && call.closed && call.cancelled)
    }

    @Test fun bodyIsClosedOnSuccessAndOnReadFailure() = runTest {
        val success = FakeCall()
        val result = async(start = CoroutineStart.UNDISPATCHED) { success.awaitBody { it.body!!.string() } }
        success.complete()
        assertEquals("test", result.await())
        assertTrue(success.closed)
        val failure = FakeCall()
        val error = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { failure.awaitBody<Unit> { throw IOException() } }.exceptionOrNull()
        }
        failure.complete()
        assertTrue(error.await() is IOException)
        assertTrue(failure.closed)
    }
}
