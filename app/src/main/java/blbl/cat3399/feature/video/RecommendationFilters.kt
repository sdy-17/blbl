package blbl.cat3399.feature.video

import android.content.Context
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import org.json.JSONArray
import org.json.JSONObject

/** Device-local rules. A visitor and each signed-in account have separate lists. */
object RecommendationFilters {
    private val minimums = linkedMapOf(0 to "不限", 30 to "30 秒", 60 to "1 分钟", 180 to "3 分钟", 300 to "5 分钟", 600 to "10 分钟")

    private val views = linkedMapOf(0L to "不限", 100L to "100", 1000L to "1 千", 10000L to "1 万", 100000L to "10 万")

    internal fun key(accountId: String?): String = "rules." + (accountId ?: "guest")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("blbl_recommendation_filters", Context.MODE_PRIVATE)

    private fun readLabels(items: JSONArray?): Map<String, String> = buildMap {
        if (items == null) return@buildMap
        for (i in 0 until items.length()) {
            val row = items.optJSONArray(i) ?: continue
            val id = row.optString(0).takeIf { it.isNotBlank() } ?: continue
            put(id, row.optString(1, id))
        }
    }

    private fun labels(values: Map<String, String>) = JSONArray().apply {
        for ((id, label) in values) put(JSONArray().put(id).put(label))
    }

    internal fun read(context: Context): RecommendationRules {
        val accountBlacks = blbl.cat3399.core.api.BiliExtrasApi.cachedAccountBlockedMids()
        val raw = prefs(context).getString(key(BiliClient.profileKey()), null)
            ?: return RecommendationRules(accountBlockedMids = accountBlacks)
        return runCatching {
            val json = JSONObject(raw)
            val terms = json.optJSONArray("keywords") ?: JSONArray()
            RecommendationRules(
                videos = readLabels(json.optJSONArray("videos")),
                creators = readLabels(json.optJSONArray("creators")),
                keywords = (0 until terms.length()).map { terms.optString(it).trim() }.filter { it.isNotEmpty() }.toSet(),
                minimumViews = json.optLong("minimumViews").takeIf { it in views } ?: 0L,
                minimumSeconds = json.optInt("minimum").takeIf { it in minimums } ?: 0,
                accountBlockedMids = accountBlacks,
            )
        }.getOrDefault(RecommendationRules(accountBlockedMids = accountBlacks))
    }

    private fun save(context: Context, rules: RecommendationRules, onChanged: () -> Unit) {
        val raw = JSONObject()
            .put("videos", labels(rules.videos))
            .put("creators", labels(rules.creators))
            .put("keywords", JSONArray(rules.keywords))
            .put("minimum", rules.minimumSeconds)
            .put("minimumViews", rules.minimumViews)
        prefs(context).edit().putString(key(BiliClient.profileKey()), raw.toString()).apply()
        onChanged()
    }

    internal fun showForCard(
        context: Context,
        card: VideoCard,
        onChanged: () -> Unit,
        report: () -> Unit,
    ) {
        val rules = read(context)
        val actions = linkedMapOf<String, () -> Unit>()
        actions["仅在本机推荐中隐藏这条视频"] = {
            save(context, rules.hide(card), onChanged)
            AppToast.show(context, "已隐藏，可在推荐过滤中撤销")
        }
        val owner = RecommendationRules.creatorKey(card)
        if (owner.isNotEmpty()) {
            actions["隐藏 UP 主　${card.ownerName.ifBlank { owner }}"] = {
                save(context, rules.blockCreator(card), onChanged)
                AppToast.show(context, "已隐藏此 UP 主的推荐，可在推荐过滤中撤销")
            }
        }
        actions["屏蔽标题关键词"] = { addKeyword(context, rules, onChanged) }
        actions["管理推荐过滤"] = { showSettings(context, onChanged) }
        actions["向哔哩哔哩反馈不感兴趣"] = report
        AppPopup.singleChoice(context, "推荐内容", actions.keys.toList(), 0) { _, label -> actions[label]?.invoke() }
    }

    private fun addKeyword(context: Context, rules: RecommendationRules, onChanged: () -> Unit) {
        AppPopup.input(
            context, "屏蔽标题关键词", initial = "", hint = "输入 1–64 个字符，忽略大小写",
            validate = { text ->
                val valid = text.trim().length in 1..64
                if (!valid) AppToast.show(context, "请输入 1–64 个字符")
                valid
            },
            onPositive = { text ->
                val updated = rules.addKeyword(text)
                if (updated != rules) save(context, updated, onChanged)
                AppToast.show(context, if (updated == rules) "关键词已存在" else "已添加关键词")
            },
        )
    }

    fun showSettings(context: Context, onChanged: () -> Unit = {}) {
        val rules = read(context)
        fun update(next: RecommendationRules) {
            if (rules == next) return
            save(context, next, onChanged)
            AppToast.show(context, "已更新本机推荐过滤")
        }
        fun remove(title: String, entries: Map<String, String>, callback: (String) -> Unit) {
            val items = entries.entries.toList().asReversed()
            if (items.isEmpty()) {
                AppToast.show(context, "暂无记录")
                return
            }
            AppPopup.singleChoice(context, "$title · 选择一项撤销", items.map { it.value }, 0) { idx, _ ->
                callback(items[idx].key)
            }
        }
        val labels = listOf(
            "最短时长　${minimums[rules.minimumSeconds]}",
            "添加标题关键词",
            "已屏蔽关键词　${rules.keywords.size}",
            "已隐藏 UP 主　${rules.creators.size}",
            "已隐藏视频　${rules.videos.size}",
            "最低播放量　${views[rules.minimumViews]}",
            "清空本账号的推荐过滤",
        )
        AppPopup.singleChoice(context, "推荐过滤 · 仅本机当前账号", labels, 0) { index, _ ->
            when (index) {
                0 -> {
                    val seconds = minimums.keys.toList()
                    AppPopup.singleChoice(context, "推荐视频最短时长", minimums.values.toList(), seconds.indexOf(rules.minimumSeconds)) { i, _ ->
                        update(rules.copy(minimumSeconds = seconds[i]))
                    }
                }
                1 -> addKeyword(context, rules, onChanged)
                2 -> remove("关键词", rules.keywords.associateWith { it }) { update(rules.copy(keywords = rules.keywords - it)) }
                3 -> remove("UP 主", rules.creators) { update(rules.copy(creators = rules.creators - it)) }
                4 -> remove("隐藏视频", rules.videos) { update(rules.copy(videos = rules.videos - it)) }
                5 -> {
                    val thresholds = views.keys.toList()
                    AppPopup.singleChoice(context, "推荐视频最低播放量", views.values.toList(), thresholds.indexOf(rules.minimumViews)) { i, _ ->
                        update(rules.copy(minimumViews = thresholds[i]))
                    }
                }
                6 -> AppPopup.confirm(context, "清空推荐过滤", "恢复所有已隐藏视频、UP 主、关键词、时长和播放量设置？", preferCancel = true, onPositive = {
                    update(RecommendationRules())
                })
            }
        }
    }
}
