package blbl.cat3399.feature.player

import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive

/** Owned by one video. A cancelled seek must not restart the same download on the next DPAD tick. */
internal class SpriteSheetStore(
    private val byteBudget: Int,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val fetch: suspend (String) -> ByteArray,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val recent = LinkedHashMap<String, ByteArray>(4, 0.75f, true)
    private val pending = LinkedHashMap<String, Deferred<ByteArray>>(3, 0.75f, true)
    private var bytes = 0

    init {
        require(byteBudget > 0)
    }

    suspend fun load(url: String): ByteArray {
        val task = synchronized(this) {
            scope.ensureActive()
            recent[url]?.let { return it }
            pending[url] ?: startDownload(url)
        }
        return task.await()
    }

    private fun startDownload(url: String): Deferred<ByteArray> {
        // Only keep work near the user's latest position during a long seek.
        if (pending.size >= 2) pending.remove(pending.keys.first())?.cancel()
        val task = scope.async(start = CoroutineStart.LAZY) {
            val data = fetch(url)
            if (data.isEmpty() || data.size > byteBudget) throw IOException("Invalid preview sheet size")
            synchronized(this@SpriteSheetStore) {
                ensureActive()
                while (recent.size >= 3 || bytes > byteBudget - data.size) {
                    bytes -= recent.remove(recent.keys.first())!!.size
                }
                recent[url] = data
                bytes += data.size
            }
            data
        }
        pending[url] = task
        task.invokeOnCompletion {
            synchronized(this) {
                if (pending[url] === task) pending.remove(url)
            }
        }
        return task
    }

    fun close() {
        scope.cancel()
        synchronized(this) {
            pending.clear()
            recent.clear()
            bytes = 0
        }
    }
}
