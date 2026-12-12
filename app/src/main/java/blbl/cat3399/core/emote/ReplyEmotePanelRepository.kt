package blbl.cat3399.core.emote

import android.content.Context
import android.util.AtomicFile
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Token -> image URL mapping used to render `[doge]`-style emotes in places where the API only
 * provides raw text (e.g. danmaku).
 *
 * Source: https://api.bilibili.com/x/emote/user/panel/web?business=reply
 *
 * - Loads a cached mapping from disk (app files dir).
 * - Refreshes at most once per day.
 */
object ReplyEmotePanelRepository {
    private const val TAG = "ReplyEmotePanel"

    private const val CACHE_DIR = "emote_cache"
    private const val CACHE_FILE = "reply_panel_v1.json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refresh = EmotePanelRefresh()

    @Volatile
    private var emoteMap: Map<String, String> = emptyMap()

    @Volatile
    private var version: Int = 0

    fun warmup(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            try {
                refresh.warmup(
                    readDisk = { loadFromDisk(appContext) },
                    request = { refreshFromNetwork(appContext) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "warmup failed error=${e.javaClass.simpleName}")
            }
        }
    }

    fun init(context: Context) = warmup(context)

    fun version(): Int = version

    fun urlForToken(token: String): String? = emoteMap[token]

    private fun cacheFile(context: Context): File {
        val dir = File(context.filesDir, CACHE_DIR)
        runCatching { dir.mkdirs() }
        return File(dir, CACHE_FILE)
    }

    private fun loadFromDisk(context: Context): Long? {
        val file = cacheFile(context)
        val raw =
            runCatching {
                AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()
                ?: return null

        return runCatching {
            val root = JSONObject(raw)
            val ts = root.optLong("fetched_at_sec", 0L).coerceAtLeast(0L)
            val mapObj = root.optJSONObject("map") ?: JSONObject()
            val out = HashMap<String, String>(mapObj.length().coerceAtLeast(0))
            val it = mapObj.keys()
            while (it.hasNext()) {
                val k = it.next().trim()
                if (k.isBlank()) continue
                val url = mapObj.optString(k, "").trim()
                if (!url.startsWith("http")) continue
                out[k] = url
            }
            if (out.isEmpty()) return@runCatching null
            emoteMap = out
            version++
            AppLog.i(TAG, "loadFromDisk size=${out.size} fetchedAtSec=$ts")
            ts
        }.onFailure { t ->
            AppLog.w(TAG, "cache parse failed error=${t.javaClass.simpleName}")
            // Do not delete files; keep the original for debugging.
            val bad =
                File(
                    file.parentFile ?: context.filesDir,
                    "${file.nameWithoutExtension}.bad_${System.currentTimeMillis()}.${file.extension}",
                )
            runCatching { file.renameTo(bad) }
        }.getOrNull()
    }

    private suspend fun refreshFromNetwork(context: Context): Long? {
        val url =
            BiliClient.withQuery(
                "https://api.bilibili.com/x/emote/user/panel/web",
                mapOf("business" to "reply"),
            )
        val json = BiliClient.getJson(url)
        val code = json.optInt("code", 0)
        if (code != 0) {
            AppLog.w(TAG, "refresh failed code=$code")
            return null
        }

        val data = json.optJSONObject("data") ?: JSONObject()
        val packages = data.optJSONArray("packages") ?: JSONArray()
        val out = HashMap<String, String>(512)
        for (i in 0 until packages.length()) {
            val pkg = packages.optJSONObject(i) ?: continue
            val emotes = pkg.optJSONArray("emote") ?: continue
            for (j in 0 until emotes.length()) {
                val e = emotes.optJSONObject(j) ?: continue
                val text = e.optString("text", "").trim()
                if (!looksLikeToken(text)) continue
                val urlStr = e.optString("url", "").trim()
                if (!urlStr.startsWith("http")) continue
                out[text] = urlStr
            }
        }
        if (out.isEmpty()) return null

        val nowSec = System.currentTimeMillis() / 1000
        emoteMap = out
        version++
        AppLog.i(TAG, "refresh ok size=${out.size} fetchedAtSec=$nowSec")

        persistToDisk(context, nowSec, out)
        return nowSec
    }

    private fun persistToDisk(context: Context, fetchedAtSec: Long, map: Map<String, String>) {
        val file = cacheFile(context)
        runCatching {
            val mapObj = JSONObject()
            for ((k, v) in map) mapObj.put(k, v)
            val root =
                JSONObject()
                    .put("fetched_at_sec", fetchedAtSec)
                    .put("map", mapObj)
            val target = AtomicFile(file)
            val stream = target.startWrite()
            try {
                stream.write(root.toString().toByteArray(Charsets.UTF_8))
                target.finishWrite(stream)
            } catch (error: Throwable) {
                target.failWrite(stream)
                throw error
            }
        }.onFailure { t ->
            AppLog.w(TAG, "persist failed error=${t.javaClass.simpleName}")
        }
    }

    private fun looksLikeToken(text: String): Boolean {
        if (text.length < 3) return false
        return text.first() == '[' && text.last() == ']'
    }
}

/** Disk and network publication share a single writer. Do not queue duplicate warmups. */
internal class EmotePanelRefresh(private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 }) {
    private val running = AtomicBoolean()
    private var diskLoaded = false
    private var fetchedAtSec: Long? = null
    private var lastAttemptSec: Long? = null

    suspend fun warmup(readDisk: () -> Long?, request: suspend () -> Long?) {
        if (!running.compareAndSet(false, true)) return
        try {
            if (!diskLoaded) {
                fetchedAtSec = readDisk()
                diskLoaded = true
            }
            val now = nowSec()
            val fetched = fetchedAtSec
            if (fetched != null && fetched > 0 && now - fetched in 0L until 86_400L) return
            // A failed refresh retains any stale mapping. Avoid retrying on every player open.
            val attempted = lastAttemptSec
            if (attempted != null && now - attempted in 0L until 60L) return
            lastAttemptSec = now
            request()?.let { fetchedAtSec = it }
        } finally {
            running.set(false)
        }
    }
}

