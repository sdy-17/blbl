package blbl.cat3399.core.api

import blbl.cat3399.core.net.BiliClient
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Public search feeds do not require the default hint's WBI metadata or a signed-in profile. */
internal class SearchKeywords(private val fetch: suspend (String) -> BiliClient.StringResponse) {
    suspend fun hot(limit: Int): List<String> {
        val size = limit.coerceIn(1, 50)
        val primary = try {
            // Reserve time for the second endpoint inside the search panel's eight-second budget.
            withTimeoutOrNull(3_500L) {
                hotList("https://s.search.bilibili.com/main/hotword?limit=$size", size)
            }.orEmpty()
        } catch (rejected: BiliApiException) {
            // A rejected or rate-limited request must be surfaced, not retried.
            throw rejected
        } catch (_: IOException) {
            emptyList()
        } catch (_: JSONException) {
            emptyList()
        }
        if (primary.isNotEmpty()) return primary
        currentCoroutineContext().ensureActive()
        return hotList("https://api.bilibili.com/x/web-interface/search/square?limit=$size", size)
    }

    private suspend fun hotList(url: String, limit: Int): List<String> {
        val json = load(url)
        val list = json.optJSONArray("list")
            ?: json.optJSONObject("data")?.optJSONObject("trending")?.optJSONArray("list")
            ?: throw IOException("Missing hot search list")
        return list.keywords(limit, "show_name", "keyword")
    }

    suspend fun suggest(term: String): List<String> {
        val query = term.trim()
        if (query.isEmpty()) return emptyList()
        val url = BiliClient.withQuery(
            "https://s.search.bilibili.com/main/suggest",
            mapOf(
                "term" to query,
                "main_ver" to "v1",
                "func" to "suggest",
                "suggest_type" to "accurate",
                "sub_type" to "tag",
            ),
        )
        val tags = load(url).optJSONObject("result")?.optJSONArray("tag")
            ?: throw IOException("Missing search suggestions")
        return tags.keywords(tags.length(), "value", "name", "term")
    }

    private suspend fun load(url: String): JSONObject {
        currentCoroutineContext().ensureActive()
        val response = fetch(url)
        currentCoroutineContext().ensureActive()
        if (!response.isSuccessful) {
            if (response.code in 500..599) throw IOException("HTTP ${response.code}")
            throw BiliApiException(response.code, "Search request rejected")
        }
        val json = JSONObject(response.body)
        val code = json.opt("code")?.toString()?.toIntOrNull() ?: throw IOException("Missing search status")
        if (code != 0) throw BiliApiException(code, "Search request failed")
        return json
    }

    private fun JSONArray.keywords(limit: Int, vararg fields: String): List<String> {
        val result = linkedMapOf<String, String>()
        for (i in 0 until length()) {
            val item = optJSONObject(i) ?: continue
            for (field in fields) {
                val raw = item.opt(field) as? String ?: continue
                val text = highlight.replace(raw, "").trim()
                if (text.isBlank()) continue
                val key = text.lowercase()
                if (key !in result) result[key] = text
                break
            }
            if (result.size == limit) break
        }
        if (length() > 0 && result.isEmpty()) throw IOException("No readable search entries")
        return result.values.toList()
    }

    private val highlight = Regex("""</?(?:em|strong|mark|span|font|b|i)\b[^>]*>""", RegexOption.IGNORE_CASE)
}
