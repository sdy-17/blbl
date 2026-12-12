package blbl.cat3399.core.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.ColorDrawable
import android.widget.ImageView
import androidx.collection.LruCache
import blbl.cat3399.R
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.prefs.PerformanceProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.WeakHashMap

object ImageLoader {
    private const val TAG = "ImageLoader"
    private class Placeholder : ColorDrawable(0xFF273142.toInt())

    fun clearMemory() = cache.evictAll()

    fun trimMemory(background: Boolean) {
        if (background) clearMemory() else cache.trimToSize(cache.size() / 2)
    }
    // The view subscriptions and request map are confined to the UI thread.
    private data class Key(val url: String, val pixelLimit: Long)
    private class Request(val job: Job) {
        val views = WeakHashMap<ImageView, Unit>()
    }
    private val requests = mutableMapOf<Key, Request>()
    private val slots = Semaphore(3)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val cache = object : LruCache<Key, Bitmap>(maxCacheBytes()) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.allocationByteCount
    }

    fun loadInto(view: ImageView, url: String?) {
        val key = normalizeImageUrl(url)?.let {
            Key(it, PerformanceProfile.current(view.context).imagePixelLimit(Runtime.getRuntime().maxMemory()))
        }
        val previous = view.getTag(R.id.tag_image_loader_url) as? Key
        if (previous != key) {
            view.setTag(R.id.tag_image_loader_url, key)
            if (previous != null) {
                requests[previous]?.let { request ->
                    request.views.remove(view)
                    if (request.views.isEmpty()) {
                        requests.remove(previous)
                        request.job.cancel()
                    }
                }
            }
        }
        if (key == null) {
            if (view.drawable !is Placeholder) view.setImageDrawable(Placeholder())
            return
        }

        if (previous == key) {
            // If we already have a non-placeholder image for the same URL, keep it to prevent
            // flicker on rebind (e.g. switching tabs triggers notifyItemRangeChanged).
            val drawable = view.drawable
            if (drawable != null && drawable !is Placeholder) return
        }

        val cached = cache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }

        if (view.drawable !is Placeholder) view.setImageDrawable(Placeholder())
        requests[key]?.let {
            it.views[view] = Unit
            return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val bmp = slots.withPermit {
                    val bytes = CoverCache.bytes(key.url, imageDownloadLimit(Runtime.getRuntime().maxMemory()))
                    withContext(Dispatchers.Default) { decodeSampled(bytes, key.pixelLimit) }
                } ?: return@launch
                if (bmp.allocationByteCount <= maxCacheBytes()) cache.put(key, bmp)
                requests[key]?.views?.keys?.toList()?.forEach { subscriber ->
                    if (subscriber.getTag(R.id.tag_image_loader_url) == key) subscriber.setImageBitmap(bmp)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w(TAG, "load failed error=${error.javaClass.simpleName}")
            } catch (error: OutOfMemoryError) {
                cache.evictAll()
                AppLog.w(TAG, "insufficient bitmap memory")
            } finally {
                if (requests[key]?.job === coroutineContext[Job]) requests.remove(key)
            }
        }
        requests[key] = Request(job).also { it.views[view] = Unit }
        job.start()
    }

    private fun decodeSampled(bytes: ByteArray, pixelLimit: Long): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inSampleSize = imageSampleSize(options.outWidth, options.outHeight, pixelLimit)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun maxCacheBytes(): Int {
        return (Runtime.getRuntime().maxMemory() / 16).coerceIn(1L, 64L * 1024 * 1024).toInt()
    }
}

/** Bound compressed payloads before decoding or allocating a full byte array. */
internal fun imageDownloadLimit(heap: Long): Int =
    (heap / 32).coerceIn(2L * 1024 * 1024, 12L * 1024 * 1024).toInt()

/** Limit both ARGB allocation and the longest side for older GPU texture limits. */
internal fun imageSampleSize(width: Int, height: Int, pixelLimit: Long): Int {
    require(width > 0 && height > 0 && pixelLimit > 0L)
    var sample = 1
    while (sample < (1 shl 30)) {
        val w = (width.toLong() + sample - 1) / sample
        val h = (height.toLong() + sample - 1) / sample
        if (w <= 4096 && h <= 4096 && w * h <= pixelLimit) break
        sample *= 2
    }
    return sample
}
