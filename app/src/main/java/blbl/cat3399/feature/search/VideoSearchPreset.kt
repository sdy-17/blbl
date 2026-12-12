package blbl.cat3399.feature.search

import android.content.Context
import blbl.cat3399.core.api.VideoSearchFilters
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.prefs.CustomPageTabConfig
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.feature.custom.CustomPageTabRegistry
import blbl.cat3399.ui.MainActivity

/** Saved ranges roll forward on refresh. Paging uses a fixed snapshot of the range. */
data class VideoSearchPreset(
    val order: VideoOrder = VideoOrder.TotalRank,
    val duration: Int = 0,
    val tid: Int = 0,
    val days: Int = 0,
) {
    val activeCount get() = listOf(duration, tid, days).count { it > 0 }

    fun snapshot() = VideoSearchFilters(duration, tid, days)

    fun encode(keyword: String): String = "${order.apiValue}:$duration:$tid:$days:${keyword.trim()}"

    fun title(keyword: String): String =
        listOfNotNull(
            keyword,
            channels[tid]?.takeIf { tid > 0 },
            durations[duration]?.takeIf { duration > 0 },
            periods[days]?.takeIf { days > 0 },
            orderLabels[order]?.takeIf { order != VideoOrder.TotalRank },
        ).joinToString(" · ")

    companion object {
        // The search endpoint uses channel IDs, not the IDs in the ranking API.
        val channels = linkedMapOf(
            0 to "全部分区", 1 to "动画", 3 to "音乐", 129 to "舞蹈", 4 to "游戏", 36 to "知识",
            188 to "科技", 234 to "运动", 223 to "汽车", 211 to "美食", 217 to "动物圈",
            119 to "鬼畜", 155 to "时尚", 5 to "娱乐", 181 to "影视", 160 to "生活",
        )
        val durations = linkedMapOf(0 to "全部时长", 1 to "10 分钟以内", 2 to "10–30 分钟", 3 to "30–60 分钟", 4 to "60 分钟以上")
        val periods = linkedMapOf(0 to "全部时间", 1 to "近 24 小时", 7 to "近 7 天", 30 to "近 30 天", 365 to "近一年")
        private val orderLabels = mapOf(
            VideoOrder.Click to "最多点击", VideoOrder.PubDate to "最新发布", VideoOrder.Dm to "最多弹幕",
            VideoOrder.Stow to "最多收藏", VideoOrder.Scores to "最多评论",
        )

        fun decode(raw: String): Pair<String, VideoSearchPreset>? {
            val fields = raw.split(':', limit = 5)
            if (fields.size != 5 || fields.last().isBlank()) return null
            val order = VideoOrder.entries.firstOrNull { it.apiValue == fields[0] } ?: return null
            val duration = fields[1].toIntOrNull()?.takeIf { it in durations } ?: return null
            val tid = fields[2].toIntOrNull()?.takeIf { it in channels } ?: return null
            val days = fields[3].toIntOrNull()?.takeIf { it in periods } ?: return null
            return fields[4].trim() to VideoSearchPreset(order, duration, tid, days)
        }
    }
}

internal fun showVideoSearchFilters(
    context: Context,
    keyword: String,
    initial: VideoSearchPreset,
    onApply: (VideoSearchPreset) -> Unit,
) {
    fun show(draft: VideoSearchPreset, focus: Int) {
        val durations = VideoSearchPreset.durations
        val channels = VideoSearchPreset.channels
        val periods = VideoSearchPreset.periods
        val labels = listOf(
            "排序　${context.getString(draft.order.labelRes)}",
            "时长　${durations[draft.duration]}",
            "分区　${channels[draft.tid]}",
            "发布时间　${periods[draft.days]}",
            "应用筛选",
            "应用并固定到自定义页",
            "重置排序和筛选",
        )
        fun <T> choose(row: Int, choices: Map<T, String>, current: T, update: (T) -> VideoSearchPreset) {
            val keys = choices.keys.toList()
            var selected = false
            AppPopup.singleChoice(
                context, labels[row].substringBefore('　'), choices.values.toList(), keys.indexOf(current),
                onDismiss = { if (!selected) show(draft, row) },
            ) { index, _ ->
                selected = true
                show(update(keys[index]), row)
            }
        }
        AppPopup.singleChoice(context, "视频排序和筛选", labels, focus) { row, _ ->
            when (row) {
                0 -> choose(row, VideoOrder.entries.associateWith { context.getString(it.labelRes) }, draft.order) { draft.copy(order = it) }
                1 -> choose(row, durations, draft.duration) { draft.copy(duration = it) }
                2 -> choose(row, channels, draft.tid) { draft.copy(tid = it) }
                3 -> choose(row, periods, draft.days) { draft.copy(days = it) }
                4 -> onApply(draft)
                5 -> {
                    if (keyword.isNotBlank()) {
                        val tab =
                            if (draft == VideoSearchPreset()) {
                                CustomPageTabConfig(CustomPageTabRegistry.TYPE_SEARCH_VIDEO, keyword)
                            } else {
                                CustomPageTabConfig(CustomPageTabRegistry.TYPE_SEARCH_VIDEO_PRESET, draft.encode(keyword))
                            }
                        val prefs = BiliClient.prefs
                        val config = prefs.customPageConfig
                        val exists = tab in config.tabs
                        prefs.customPageConfig = config.copy(enabled = true, tabs = if (exists) config.tabs else config.tabs + tab)
                        (context as? MainActivity)?.syncSidebarNavState()
                        AppToast.show(context, if (exists) "自定义页已包含此搜索" else "已固定到自定义页")
                    }
                    onApply(draft)
                }
                6 -> show(VideoSearchPreset(), 4)
            }
        }
    }
    show(initial, 0)
}
