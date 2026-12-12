package blbl.cat3399.feature.live

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Confined to the main thread. Superseded loads cannot apply a stale URL or error. */
internal class LivePlaybackRequests {
    private var job: Job? = null
    val loading: Boolean get() = job?.isActive == true

    fun cancel() {
        val old = job
        job = null
        old?.cancel()
    }

    fun launchLatest(scope: CoroutineScope, load: suspend (isCurrent: () -> Boolean) -> Unit) {
        cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext[Job]
            load { mine === job && mine?.isActive == true }
        }
        job = next
        next.start()
    }

    fun retryAfter(
        scope: CoroutineScope,
        seconds: Int,
        allowed: () -> Boolean,
        onTick: (Int) -> Unit,
        retry: () -> Unit,
    ) {
        launchLatest(scope) { current ->
            for (remaining in seconds downTo 1) {
                if (!current() || !allowed()) return@launchLatest
                onTick(remaining)
                delay(1_000L)
            }
            if (current() && allowed()) retry()
        }
    }
}
