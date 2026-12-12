package blbl.cat3399.core.emote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.collection.LruCache
import blbl.cat3399.core.image.imageSampleSize
import blbl.cat3399.core.image.normalizeImageUrl
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

object EmoteBitmapLoader {
    private const val TAG = "EmoteBitmapLoader"
    private const val PIXELS = 256L * 256
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val slots = Semaphore(2)
    private val lock = Any()
    private val requests = EmoteRequests<Bitmap>()
    private val heapBytes = Runtime.getRuntime().maxMemory()
    private val cache = object : LruCache<String, Bitmap>(emoteCacheBytes(heapBytes)) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun trimMemory(background: Boolean) {
        synchronized(lock) {
            if (background) cache.evictAll() else cache.trimToSize(cache.size() / 2)
        }
    }

    fun getCached(url: String): Bitmap? {
        val key = normalizeImageUrl(url) ?: return null
        return synchronized(lock) { cache.get(key) }
    }

    fun prefetch(url: String?) = request(url, null)

    fun load(url: String, onResult: (Bitmap?) -> Unit) = request(url, onResult)

    private fun request(url: String?, callback: ((Bitmap?) -> Unit)?) {
        val key = normalizeImageUrl(url)
        if (key == null) {
            callback?.invoke(null)
            return
        }
        val cached: Bitmap?
        val decision = synchronized(lock) {
            cached = cache.get(key)
            if (cached != null) EmoteRequestResult.IMMEDIATE
            else requests.enqueue(key, callback, SystemClock.elapsedRealtime())
        }
        when (decision) {
            EmoteRequestResult.IMMEDIATE -> callback?.invoke(cached)
            EmoteRequestResult.JOINED -> Unit
            EmoteRequestResult.START -> scope.launch { fetch(key) }
        }
    }

    private suspend fun fetch(key: String) {
        var result: Bitmap? = null
        try {
            result = slots.withPermit {
                val bytes = BiliClient.getBytes(key, maxBytes = emoteDownloadLimit(heapBytes))
                withContext(Dispatchers.Default) { decodeSampled(bytes) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "load failed error=${e.javaClass.simpleName}")
        } catch (_: OutOfMemoryError) {
            trimMemory(background = true)
            AppLog.w(TAG, "insufficient bitmap memory")
        } finally {
            val callbacks = synchronized(lock) {
                result?.let { if (it.allocationByteCount <= emoteCacheBytes(heapBytes)) cache.put(key, it) }
                requests.finish(key, result == null, SystemClock.elapsedRealtime())
            }
            callbacks.forEach { callback -> runCatching { callback(result) } }
        }
    }

    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inSampleSize = imageSampleSize(options.outWidth, options.outHeight, PIXELS)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}

internal fun emoteCacheBytes(heap: Long) =
    (heap / 32).coerceIn(512L * 1024, 8L * 1024 * 1024).toInt()

internal fun emoteDownloadLimit(heap: Long) =
    (heap / 128).coerceIn(256L * 1024, 2L * 1024 * 1024).toInt()

internal enum class EmoteRequestResult { START, JOINED, IMMEDIATE }

/** Guarded by the loader lock together with the bitmap cache. Prefetch never registers a waiter. */
internal class EmoteRequests<T> {
    private val pending = HashMap<String, MutableList<(T?) -> Unit>>()
    private val retryAt = LinkedHashMap<String, Long>()
    private var waiters = 0

    fun enqueue(key: String, callback: ((T?) -> Unit)?, nowMs: Long): EmoteRequestResult {
        if ((retryAt[key] ?: 0L) > nowMs || (callback != null && waiters >= 1024)) return EmoteRequestResult.IMMEDIATE
        val existing = pending[key]
        // Leave capacity for visible text even in a dense stream of danmaku.
        val limit = if (callback == null) 24 else 96
        if (existing == null && pending.size >= limit) return EmoteRequestResult.IMMEDIATE
        val listeners = existing ?: ArrayList<(T?) -> Unit>().also { pending[key] = it }
        if (callback != null) {
            listeners.add(callback)
            waiters++
        }
        return if (existing == null) EmoteRequestResult.START else EmoteRequestResult.JOINED
    }

    fun finish(key: String, failed: Boolean, nowMs: Long): List<(T?) -> Unit> {
        val listeners = pending.remove(key).orEmpty()
        waiters -= listeners.size
        retryAt.remove(key)
        if (failed) {
            // The renderer can ask for the same unavailable URL on every frame.
            retryAt[key] = nowMs + 15_000L
            if (retryAt.size > 128) retryAt.remove(retryAt.keys.first())
        }
        return listeners
    }
}
