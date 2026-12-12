package blbl.cat3399.feature.live

import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.feature.player.danmaku.mergeRepeatedDanmaku
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

/** Only ordinary messages enter the bounded queue. Super Chats retain their own delivery path. */
internal class LiveDanmakuBatches(
    private val intervalMs: Long,
    private val merge: Boolean,
) {
    private val queue = Channel<LiveMessageClient.LiveDanmakuEvent>(CAPACITY, BufferOverflow.DROP_OLDEST)

    fun offer(event: LiveMessageClient.LiveDanmakuEvent) {
        queue.trySend(event)
    }

    suspend fun consume(now: () -> Int, submit: (List<Danmaku>) -> Unit) {
        try {
            for (first in queue) {
                // Live merges use a shorter window than VOD to avoid delaying reactions for seconds.
                delay(if (merge) maxOf(intervalMs, 200L) else intervalMs)
                val time = now()
                val items = ArrayList<Danmaku>()
                items.add(first.toDanmaku(time))
                while (items.size < CAPACITY) {
                    val event = queue.tryReceive().getOrNull() ?: break
                    items.add(event.toDanmaku(time))
                }
                submit(if (merge) mergeRepeatedDanmaku(items) else items)
            }
        } finally {
            queue.cancel()
        }
    }

    private fun LiveMessageClient.LiveDanmakuEvent.toDanmaku(time: Int) =
        Danmaku(timeMs = time, mode = 1, text = text, color = color, fontSize = 25, weight = 0)

    private companion object {
        const val CAPACITY = 256
    }
}
