package blbl.cat3399.core.api

import blbl.cat3399.core.model.FavFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/** Lists may be null on an empty account, but a broken response must not erase the loaded rows. */
internal fun JSONObject.libraryRows(
    field: String = "list",
    emptyPage: Boolean = false,
): JSONArray {
    optJSONArray(field)?.let { return it }
    val count = optInt("total", optInt("count", -1))
    check(isNull(field) && (count == 0 || emptyPage)) { "invalid_library_$field" }
    return JSONArray()
}

internal fun JSONObject.folderMediaRows(query: FavoriteQuery, page: Int): JSONArray {
    // info.media_count counts the whole folder, including items outside this search.
    val terminal = has("medias") && !optBoolean("has_more", true)
    val empty = optJSONObject("info")?.optInt("media_count", -1) == 0 ||
        (terminal && (query.keyword.isNotBlank() || page > 1))
    val medias = libraryRows("medias", empty)
    check(medias.length() > 0 || !optBoolean("has_more")) { "missing_favorite_page" }
    return medias
}

internal fun JSONObject.libraryAccountMid(owner: String): Long {
    val code = optInt("code", -1)
    if (code != 0) throw BiliApiException(code, "nav")
    val data = checkNotNull(optJSONObject("data")) { "missing_nav" }
    if (!data.optBoolean("isLogin", true)) throw BiliApiException(-101, "nav")
    val mid = data.optLong("mid")
    check(mid > 0) { "missing_mid" }
    if (owner.startsWith("mid:") && owner != "mid:$mid") throw BiliApiException(-101, "account_changed")
    return mid
}

/** The list endpoint often omits covers. Keep folder order, and bound extra requests on TV. */
internal suspend fun List<FavFolder>.withFolderCovers(fetch: suspend (Long) -> String?): List<FavFolder> {
    val missing = indices.filter { this[it].mediaCount > 0 && this[it].coverUrl.isNullOrBlank() }
    if (missing.isEmpty()) return this
    val permits = Semaphore(3)
    val covers = coroutineScope {
        missing.map { index ->
            async {
                permits.withPermit {
                    try {
                        fetch(this@withFolderCovers[index].mediaId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }.awaitAll()
    }
    val enriched = toMutableList()
    missing.forEachIndexed { n, index ->
        val cover = covers[n]
        if (!cover.isNullOrBlank() && cover != "null") enriched[index] = this[index].copy(coverUrl = cover)
    }
    return enriched
}
