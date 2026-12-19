package blbl.cat3399.core.api

import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.net.WbiSigner
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class VideoAiSummaryPoint(
    val content: String,
    val timestampSec: Long,
)

data class VideoAiSummarySection(
    val title: String,
    val timestampSec: Long,
    val points: List<VideoAiSummaryPoint>,
)

data class VideoAiSummary(
    val summary: String,
    val sections: List<VideoAiSummarySection>,
) {
    fun isEmpty(): Boolean = summary.isBlank() && sections.isEmpty()
}

data class PopularWeeklySeries(
    val number: Int,
    val label: String,
    val items: List<VideoCard>,
)

object BiliExtrasApi {
    private const val TAG = "BiliExtrasApi"
    private const val BASE = "https://api.bilibili.com"
    private const val BLACKLIST_TTL_MS = 30L * 60L * 1000L

    private val aiSummaryCache = ConcurrentHashMap<String, VideoAiSummary>()

    @Volatile
    private var cachedBlacklistProfile: String = ""

    @Volatile
    private var cachedBlacklistAtMs: Long = 0L

    @Volatile
    private var cachedBlockedMids: Set<Long> = emptySet()

    fun cachedAccountBlockedMids(): Set<Long> {
        val profile = BiliClient.profileKey()
        if (profile == "guest") return emptySet()
        return if (profile == cachedBlacklistProfile) cachedBlockedMids else emptySet()
    }

    suspend fun refreshAccountBlockedMidsIfNeeded(force: Boolean = false): Set<Long> {
        val profile = BiliClient.profileKey()
        if (profile == "guest" || !BiliClient.cookies.hasSessData()) {
            cachedBlacklistProfile = profile
            cachedBlockedMids = emptySet()
            cachedBlacklistAtMs = System.currentTimeMillis()
            return emptySet()
        }
        val now = System.currentTimeMillis()
        if (!force && profile == cachedBlacklistProfile && now - cachedBlacklistAtMs < BLACKLIST_TTL_MS) {
            return cachedBlockedMids
        }
        return runCatching {
            val collected = LinkedHashSet<Long>()
            for (pn in 1..5) {
                val url = "$BASE/x/relation/blacks?pn=$pn&ps=50&jsonp=jsonp"
                val json = BiliClient.getJson(url)
                if (json.optInt("code", -1) != 0) break
                val pageMids = parseBlockedMids(json)
                if (pageMids.isEmpty()) break
                collected.addAll(pageMids)
                val total = json.optJSONObject("data")?.optInt("total", 0) ?: 0
                if (collected.size >= total || pageMids.size < 50) break
            }
            cachedBlacklistProfile = profile
            cachedBlockedMids = collected
            cachedBlacklistAtMs = System.currentTimeMillis()
            collected
        }.getOrElse { t ->
            AppLog.w(TAG, "refreshAccountBlockedMids failed", t)
            cachedAccountBlockedMids()
        }
    }

    suspend fun videoAiSummary(
        bvid: String,
        cid: Long,
        upMid: Long? = null,
    ): VideoAiSummary? {
        val safeBvid = bvid.trim()
        if (safeBvid.isBlank() || cid <= 0L) return null
        val cacheKey = "$safeBvid:$cid"
        aiSummaryCache[cacheKey]?.let { return it }

        val params =
            buildMap {
                put("bvid", safeBvid)
                put("cid", cid.toString())
                upMid?.takeIf { it > 0L }?.let { put("up_mid", it.toString()) }
                put("web_location", "333.788")
            }
        val url = signedWbiUrl("/x/web-interface/view/conclusion/get", params)
        val json = BiliClient.getJson(url)
        val code = json.optInt("code", -1)
        if (code != 0) {
            AppLog.w(TAG, "videoAiSummary code=$code msg=${json.optString("message")}")
            return null
        }
        val parsed = parseAiSummary(json)
        if (parsed != null && !parsed.isEmpty()) {
            if (aiSummaryCache.size > 40) aiSummaryCache.clear()
            aiSummaryCache[cacheKey] = parsed
        }
        return parsed
    }

    suspend fun popularWeeklyLatest(): PopularWeeklySeries {
        val listJson = BiliClient.getJson("$BASE/x/web-interface/popular/series/list")
        if (listJson.optInt("code", -1) != 0) {
            throw BiliApiException(listJson.optInt("code", -1), listJson.optString("message", "加载每周必看目录失败"))
        }
        val seriesArr = listJson.optJSONObject("data")?.optJSONArray("list") ?: JSONArray()
        var latestNumber = 0
        var latestLabel = ""
        for (i in 0 until seriesArr.length()) {
            val item = seriesArr.optJSONObject(i) ?: continue
            val number = item.optInt("number", 0)
            if (number > latestNumber) {
                latestNumber = number
                latestLabel = item.optString("name", "").trim().ifBlank { "第${number}期" }
            }
        }
        if (latestNumber <= 0) {
            return PopularWeeklySeries(number = 0, label = "", items = emptyList())
        }
        val oneUrl = signedWbiUrl("/x/web-interface/popular/series/one", mapOf("number" to latestNumber.toString()))
        val oneJson = BiliClient.getJson(oneUrl)
        val code = oneJson.optInt("code", -1)
        if (code != 0) {
            throw BiliApiException(code, oneJson.optString("message", "加载每周必看失败"))
        }
        return PopularWeeklySeries(
            number = latestNumber,
            label = latestLabel,
            items = parsePopularCards(oneJson),
        )
    }

    suspend fun popularPrecious(): List<VideoCard> {
        val json = BiliClient.getJson("$BASE/x/web-interface/popular/precious")
        val code = json.optInt("code", -1)
        if (code != 0) {
            throw BiliApiException(code, json.optString("message", "加载入站必刷失败"))
        }
        return parsePopularCards(json)
    }

    suspend fun popularRankingAll(): List<VideoCard> {
        val url = signedWbiUrl("/x/web-interface/ranking/v2", mapOf("rid" to "0", "type" to "all"))
        val json = BiliClient.getJson(url)
        val code = json.optInt("code", -1)
        if (code != 0) {
            throw BiliApiException(code, json.optString("message", "加载全站总榜失败"))
        }
        return parsePopularCards(json)
    }

    suspend fun liveRoomEntryAndHeartbeat(roomId: Long, isEntry: Boolean) {
        if (roomId <= 0L || !BiliClient.cookies.hasSessData()) return
        val csrf = BiliClient.cookies.getCookieValue("bili_jct").orEmpty().trim()
        if (csrf.isBlank()) return
        runCatching {
            if (isEntry) {
                BiliClient.postFormJson(
                    url = "https://api.live.bilibili.com/xlive/web-room/v1/index/roomEntryAction",
                    form =
                        mapOf(
                            "room_id" to roomId.toString(),
                            "platform" to "pc",
                            "csrf_token" to csrf,
                            "csrf" to csrf,
                            "visit_id" to "",
                        ),
                    headers =
                        mapOf(
                            "Referer" to "https://live.bilibili.com/$roomId",
                            "Origin" to "https://live.bilibili.com",
                        ),
                )
            }
            BiliClient.postFormJson(
                url = "https://api.live.bilibili.com/relation/v1/Feed/heartBeat",
                form =
                    mapOf(
                        "room_id" to roomId.toString(),
                        "csrf_token" to csrf,
                        "csrf" to csrf,
                    ),
                headers =
                    mapOf(
                        "Referer" to "https://live.bilibili.com/$roomId",
                        "Origin" to "https://live.bilibili.com",
                    ),
            )
        }.onFailure { t ->
            AppLog.d(TAG, "live heartbeat ignored roomId=$roomId err=${t.message}")
        }
    }

    private suspend fun signedWbiUrl(path: String, params: Map<String, String>): String {
        val keys = BiliClient.ensureWbiKeys()
        val signed = WbiSigner.signQuery(params, keys)
        val builder = "$BASE$path".toHttpUrl().newBuilder()
        for ((k, v) in signed) {
            builder.addQueryParameter(k, v)
        }
        return builder.build().toString()
    }

    internal fun parseBlockedMids(json: JSONObject): Set<Long> {
        val arr = json.optJSONObject("data")?.optJSONArray("list") ?: return emptySet()
        val out = LinkedHashSet<Long>(arr.length())
        for (i in 0 until arr.length()) {
            val mid = arr.optJSONObject(i)?.optLong("mid", 0L) ?: 0L
            if (mid > 0L) out.add(mid)
        }
        return out
    }

    internal fun parseAiSummary(json: JSONObject): VideoAiSummary? {
        val data = json.optJSONObject("data") ?: return null
        val modelResult = data.optJSONObject("model_result") ?: return null
        val resultType = modelResult.optInt("result_type", -1)
        if (resultType == 0) return null
        val summary = modelResult.optString("summary", "").trim()
        val outlineArr = modelResult.optJSONArray("outline") ?: JSONArray()
        val sections = ArrayList<VideoAiSummarySection>(outlineArr.length())
        for (i in 0 until outlineArr.length()) {
            val secObj = outlineArr.optJSONObject(i) ?: continue
            val title = secObj.optString("title", "").trim()
            val timestamp = secObj.optLong("timestamp", 0L).coerceAtLeast(0L)
            val partArr = secObj.optJSONArray("part_outline") ?: JSONArray()
            val points = ArrayList<VideoAiSummaryPoint>(partArr.length())
            for (j in 0 until partArr.length()) {
                val ptObj = partArr.optJSONObject(j) ?: continue
                val content = ptObj.optString("content", "").trim()
                if (content.isBlank()) continue
                val ptTs = ptObj.optLong("timestamp", timestamp).coerceAtLeast(0L)
                points.add(VideoAiSummaryPoint(content = content, timestampSec = ptTs))
            }
            if (title.isNotBlank() || points.isNotEmpty()) {
                sections.add(
                    VideoAiSummarySection(
                        title = title,
                        timestampSec = timestamp,
                        points = points,
                    ),
                )
            }
        }
        val result = VideoAiSummary(summary = summary, sections = sections)
        return result.takeIf { !it.isEmpty() }
    }

    internal fun parsePopularCards(json: JSONObject): List<VideoCard> {
        val arr = json.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<VideoCard>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val bvid = item.optString("bvid", "").trim()
            val title = item.optString("title", "").trim()
            if (bvid.isBlank() || title.isBlank()) continue
            val owner = item.optJSONObject("owner")
            val stat = item.optJSONObject("stat")
            val cover = normalizeCoverUrl(item.optString("pic", ""))
            out.add(
                VideoCard(
                    bvid = bvid,
                    cid = item.optLong("cid", 0L).takeIf { it > 0L },
                    aid = item.optLong("aid", 0L).takeIf { it > 0L },
                    title = title,
                    coverUrl = cover,
                    durationSec = item.optInt("duration", 0).coerceAtLeast(0),
                    ownerName = owner?.optString("name", "")?.trim().orEmpty(),
                    ownerFace = owner?.optString("face", "")?.trim()?.let(::normalizeCoverUrl)?.takeIf { it.isNotBlank() },
                    ownerMid = owner?.optLong("mid", 0L)?.takeIf { it > 0L },
                    view = stat?.optLong("view", -1L)?.takeIf { it >= 0L },
                    danmaku = stat?.optLong("danmaku", -1L)?.takeIf { it >= 0L },
                    pubDate = item.optLong("pubdate", 0L).takeIf { it > 0L },
                    pubDateText = null,
                    isChargingArc = item.optBoolean("is_upower_exclusive", false),
                    isPortrait = VideoCard.isPortraitDimensionJson(item.optJSONObject("dimension")),
                ),
            )
        }
        return out
    }

    private fun normalizeCoverUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("//")) return "https:$trimmed"
        if (trimmed.startsWith("http://")) return "https://${trimmed.removePrefix("http://")}"
        return trimmed
    }
}
