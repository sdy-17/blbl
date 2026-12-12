package blbl.cat3399.feature.player

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** A paused engine still buffers, but need not repaint four times a second. */
internal class PlaybackProgressTicker {
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun changed() {
        wake.trySend(Unit)
    }

    suspend fun waitForNextTick(interval: Long, paused: Boolean) {
        if (paused) {
            withTimeoutOrNull(1_000L) { wake.receive() }
        } else {
            delay(interval)
        }
    }
}
