package blbl.cat3399.core.note

import androidx.collection.LruCache
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class NoteImage(
    val url: String,
    val width: Int? = null,
    val height: Int? = null,
)

object NoteImageRepository {
    private const val TAG = "NoteImageRepo"
    private const val MAX_CACHE_ITEMS = 256

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Any()

    private val cache =
        object : LruCache<Long, List<NoteImage>>(MAX_CACHE_ITEMS) {
            override fun sizeOf(key: Long, value: List<NoteImage>): Int = 1
        }

    private val waiters = HashMap<Long, MutableList<(List<NoteImage>) -> Unit>>()

    fun load(cvid: Long, onResult: (List<NoteImage>) -> Unit) {
        // Always dispatch callbacks, even on a cache hit. A synchronous update inside
        // RecyclerView.onBindViewHolder would notify an adapter during layout.
        if (cvid <= 0) {
            scope.launch { onResult(emptyList()) }
            return
        }
        val hit = synchronized(lock) {
            cache.get(cvid) ?: run {
                waiters[cvid]?.let { it.add(onResult); return }
                waiters[cvid] = mutableListOf(onResult)
                null
            }
        }
        scope.launch {
            if (hit != null) {
                onResult(hit)
                return@launch
            }
            val result = try {
                withContext(Dispatchers.IO) { fetchNoteImages(cvid) }
            } catch (cancelled: CancellationException) {
                synchronized(lock) { waiters.remove(cvid) }
                throw cancelled
            } catch (e: Exception) {
                AppLog.w(TAG, "load failed error=${e.javaClass.simpleName}")
                null
            }
            val callbacks = synchronized(lock) {
                if (result != null) cache.put(cvid, result)
                waiters.remove(cvid).orEmpty()
            }
            for (callback in callbacks) runCatching { callback(result.orEmpty()) }
        }
    }

    private suspend fun fetchNoteImages(cvid: Long): List<NoteImage> {
        val url =
            BiliClient.withQuery(
                "https://api.bilibili.com/x/note/publish/info",
                mapOf("cvid" to cvid.toString()),
            )
        val json = BiliClient.getJson(url)
        val code = json.optInt("code", 0)
        if (code != 0) {
            throw java.io.IOException("Note request failed with code $code")
        }

        val data = json.optJSONObject("data") ?: JSONObject()
        val content = data.optString("content", "").trim()
        return extractFirstImagesFromContent(content, limit = 3)
    }

    internal fun extractFirstImagesFromContent(content: String, limit: Int): List<NoteImage> {
        if (content.isBlank() || limit <= 0) return emptyList()
        if (!content.startsWith("[")) return emptyList()

        val arr = runCatching { JSONArray(content) }.getOrNull() ?: return emptyList()
        val out = ArrayList<NoteImage>(minOf(limit, 3))
        for (i in 0 until arr.length()) {
            if (out.size >= limit) break
            val obj = arr.optJSONObject(i) ?: continue
            val insert = obj.optJSONObject("insert") ?: continue
            val img = insert.optJSONObject("imageUpload") ?: continue
            val rawUrl = img.optString("url", "").trim()
            val url =
                when {
                    rawUrl.startsWith("https://") || rawUrl.startsWith("http://") -> rawUrl
                    rawUrl.startsWith("//") -> "https:$rawUrl"
                    else -> continue
                }
            if (url.isBlank()) continue
            if (out.any { it.url == url }) continue
            out.add(
                NoteImage(
                    url = url,
                    width = img.optInt("width", 0).takeIf { it > 0 },
                    height = img.optInt("height", 0).takeIf { it > 0 },
                ),
            )
        }
        return out
    }
}
