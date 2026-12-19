@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package blbl.cat3399.feature.player

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.util.Locale

internal enum class DebugStreamKind { VIDEO, AUDIO, MAIN }

/**
 * Remembers recently healthy and recently failed CDN hosts across playback sessions
 * so subsequent videos prefer working nodes immediately instead of failing through dead ones first.
 */
internal object CdnHostPreference {
    private const val GOOD_HOST_TTL_MS = 15L * 60L * 1000L
    private const val BAD_HOST_TTL_MS = 10L * 60L * 1000L
    private const val MAX_TRACKED_HOSTS = 32

    private val goodHosts = LinkedHashMap<String, Long>()
    private val badHosts = LinkedHashMap<String, Long>()

    @Synchronized
    fun recordSuccess(host: String?, nowMs: Long = System.currentTimeMillis()) {
        val key = normalizeHost(host) ?: return
        badHosts.remove(key)
        goodHosts.remove(key)
        goodHosts[key] = nowMs
        trimToLimit(goodHosts)
    }

    @Synchronized
    fun recordFailure(host: String?, nowMs: Long = System.currentTimeMillis()) {
        val key = normalizeHost(host) ?: return
        goodHosts.remove(key)
        badHosts.remove(key)
        badHosts[key] = nowMs
        trimToLimit(badHosts)
    }

    @Synchronized
    fun clear() {
        goodHosts.clear()
        badHosts.clear()
    }

    @Synchronized
    fun <T> prioritize(
        items: List<T>,
        hostOf: (T) -> String?,
        nowMs: Long = System.currentTimeMillis(),
    ): List<T> {
        if (items.size <= 1) return items
        pruneExpired(nowMs)
        if (goodHosts.isEmpty() && badHosts.isEmpty()) return items

        return items
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<T>>(
                    { bucketFor(normalizeHost(hostOf(it.value))) },
                    { goodOrderRank(normalizeHost(hostOf(it.value))) },
                    { it.index },
                ),
            )
            .map { it.value }
    }

    fun prioritizeUris(uris: List<Uri>, nowMs: Long = System.currentTimeMillis()): List<Uri> =
        prioritize(uris, hostOf = { it.host }, nowMs = nowMs)

    private fun bucketFor(host: String?): Int {
        if (host == null) return 1
        if (host in goodHosts) return 0
        if (host in badHosts) return 2
        return 1
    }

    private fun goodOrderRank(host: String?): Long {
        if (host == null) return 0L
        val ts = goodHosts[host] ?: return 0L
        return -ts
    }

    private fun pruneExpired(nowMs: Long) {
        goodHosts.entries.removeAll { nowMs - it.value > GOOD_HOST_TTL_MS }
        badHosts.entries.removeAll { nowMs - it.value > BAD_HOST_TTL_MS }
    }

    private fun trimToLimit(map: LinkedHashMap<String, Long>) {
        while (map.size > MAX_TRACKED_HOSTS) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
    }

    private fun normalizeHost(host: String?): String? =
        host?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
}

internal class CdnFailoverState(
    val kind: DebugStreamKind,
    candidates: List<Uri>,
) {
    val candidates: List<Uri> = CdnHostPreference.prioritizeUris(candidates)

    @Volatile
    private var preferredIndex: Int = 0

    @Synchronized
    fun getPreferredIndex(): Int {
        val last = candidates.lastIndex
        return preferredIndex.coerceIn(0, last.coerceAtLeast(0))
    }

    @Synchronized
    fun prefer(index: Int) {
        val last = candidates.lastIndex
        preferredIndex = index.coerceIn(0, last.coerceAtLeast(0))
    }
}

internal class CdnFailoverDataSourceFactory(
    private val upstreamFactory: DataSource.Factory,
    private val state: CdnFailoverState,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = CdnFailoverDataSource(upstreamFactory, state)
}

internal class CdnFailoverDataSource(
    private val upstreamFactory: DataSource.Factory,
    private val state: CdnFailoverState,
) : DataSource {
    private var upstream: DataSource? = null
    private val transferListeners = ArrayList<TransferListener>(2)

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners.add(transferListener)
        upstream?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        closeQuietly()
        val candidates = state.candidates
        if (candidates.isEmpty()) throw IOException("No CDN candidates (kind=${state.kind})")

        val start = state.getPreferredIndex()
        var lastException: IOException? = null
        for (attempt in candidates.indices) {
            val idx = (start + attempt) % candidates.size
            val uri = candidates[idx]
            val ds = upstreamFactory.createDataSource()
            transferListeners.forEach { ds.addTransferListener(it) }
            val spec = dataSpec.buildUpon().setUri(uri).build()
            try {
                val openedLength = ds.open(spec)
                upstream = ds
                state.prefer(idx)
                CdnHostPreference.recordSuccess(uri.host)
                return openedLength
            } catch (e: IOException) {
                runCatching { ds.close() }
                CdnHostPreference.recordFailure(uri.host)
                lastException = e
            }
        }
        throw lastException ?: IOException("Failed to open any CDN candidate (kind=${state.kind})")
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val ds = upstream ?: throw IllegalStateException("read() before open() (kind=${state.kind})")
        return ds.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = upstream?.uri

    override fun close() {
        closeQuietly()
    }

    private fun closeQuietly() {
        runCatching { upstream?.close() }
        upstream = null
    }
}
