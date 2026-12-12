package blbl.cat3399.core.net

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Invalid or cancelled fetches never fill the cache. A clock rollback expires the value. */
internal class MetadataCache<T : Any>(
    private val lifetimeSec: Long,
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private data class Entry<T>(val value: T, val time: Long)
    @Volatile private var entry: Entry<T>? = null
    private val lock = Mutex()

    private fun fresh() = entry?.takeIf { nowSec() - it.time in 0 until lifetimeSec }?.value

    suspend fun get(fetch: suspend () -> T): T = fresh() ?: lock.withLock {
        fresh() ?: fetch().also { entry = Entry(it, nowSec()) }
    }
}
