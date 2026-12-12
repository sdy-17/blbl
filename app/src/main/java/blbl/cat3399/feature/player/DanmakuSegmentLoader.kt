package blbl.cat3399.feature.player

import blbl.cat3399.core.model.Danmaku
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** All state is main-thread confined. The fetcher does the network and filter work off thread. */
internal class DanmakuSegmentLoader {
    private var worker: Job? = null
    private var running: Int? = null
    private var pending: List<Int> = emptyList()

    fun request(
        scope: CoroutineScope,
        segments: List<Int>,
        fetch: suspend (Int) -> List<Danmaku>?,
        commit: (Int, List<Danmaku>) -> Unit,
    ) {
        val active = running
        if (active != null && active in segments && worker?.isActive == true) {
            // A progress tick extends the same window. Do not cancel the in-flight segment.
            pending = segments.filterNot { it == active }
            return
        }
        cancel()
        if (segments.isEmpty()) return
        pending = segments
        val next = scope.launch(start = CoroutineStart.LAZY) {
            while (isActive && pending.isNotEmpty()) {
                val segment = pending.first()
                pending = pending.drop(1)
                running = segment
                val items = fetch(segment)
                if (!isActive) return@launch
                running = null
                if (items != null) commit(segment, items)
            }
        }
        worker = next
        next.start()
    }

    fun cancel() {
        worker?.cancel()
        worker = null
        pending = emptyList()
        running = null
    }
}
