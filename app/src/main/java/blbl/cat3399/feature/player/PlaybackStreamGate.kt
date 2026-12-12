package blbl.cat3399.feature.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Main-thread boundary between fetching a stream and installing it on the player.
 * onStart opens the gate only after restoring the surface, seek position and playback intent.
 * Cancelling a waiting load (new media, newer settings or exit) leaves other waiters intact.
 */
internal class PlaybackStreamGate {
    private var stopped: CompletableDeferred<Unit>? = null

    fun stop() {
        if (stopped == null) stopped = CompletableDeferred()
    }

    fun start() {
        val waiting = stopped ?: return
        stopped = null
        waiting.complete(Unit)
    }

    suspend fun awaitStart() {
        currentCoroutineContext().ensureActive()
        while (true) (stopped ?: return).await()
    }

    suspend fun <T> load(automatic: Boolean, fetch: suspend () -> T): T {
        awaitStart()
        val result = try {
            fetch()
        } catch (e: IOException) {
            // Scheduled renewal has a lead time. A temporary outage need not interrupt playback.
            val transient = e is SocketException || e is SocketTimeoutException || e is UnknownHostException || e is EOFException
            if (!automatic || !transient) throw e
            delay(5_000L)
            awaitStart()
            fetch()
        }
        awaitStart()
        return result
    }
}
