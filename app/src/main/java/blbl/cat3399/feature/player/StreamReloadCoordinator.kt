package blbl.cat3399.feature.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Only the latest request for this player may replace its source. Called on the main thread. */
internal class StreamReloadCoordinator {
    private var job: Job? = null
    val isRunning: Boolean get() = job?.isActive == true

    fun replace(scope: CoroutineScope, block: suspend CoroutineScope.() -> Unit) {
        cancel()
        // Store the job first. A synchronous player callback can itself request another reload.
        val next = scope.launch(start = CoroutineStart.LAZY, block = block)
        job = next
        next.start()
    }

    // A scheduled renewal must not cancel an in-flight quality selection or decoder fallback.
    suspend fun awaitIdle() {
        while (true) (job?.takeIf { it.isActive } ?: return).join()
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
