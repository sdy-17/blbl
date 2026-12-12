package blbl.cat3399.feature.my

import blbl.cat3399.core.api.BiliApi.PagedResult
import blbl.cat3399.core.model.BangumiSeason

internal enum class FollowStatus {
    ALL, STARTED, UNSTARTED, NEW_EPISODES, AIRING, COMPLETED;

    fun accepts(season: BangumiSeason): Boolean = with(season) {
        when (this@FollowStatus) {
            ALL -> true
            STARTED -> hasProgress()
            UNSTARTED -> !hasProgress()
            NEW_EPISODES -> lastEpIndex != null && newestEpIndex != null && lastEpIndex < newestEpIndex
            AIRING -> isFinish == false
            COMPLETED -> isFinish == true
        }
    }

    private fun BangumiSeason.hasProgress(): Boolean {
        if (lastEpIndex != null || lastEpId != null) return true
        val text = progressText?.trim().orEmpty()
        return text.isNotEmpty() && !text.startsWith("未") && !text.startsWith("尚未") && !text.startsWith("暂无")
    }
}

internal data class FollowFilter(val title: String = "", val status: FollowStatus = FollowStatus.ALL) {
    private val words = title.trim().split(Regex("""[\s　]+""")).filter(String::isNotEmpty)
    val active get() = words.isNotEmpty() || status != FollowStatus.ALL

    fun accepts(season: BangumiSeason) = status.accepts(season) && words.all { season.title.contains(it, true) }
}

internal data class FollowAnchor(val seasonId: Long, val position: Int) {
    fun resolve(rows: List<BangumiSeason>): Int? {
        if (rows.isEmpty()) return null
        return rows.indexOfFirst { it.seasonId == seasonId }.takeIf { it >= 0 } ?: position.coerceIn(rows.indices)
    }
}

/** A page is replaced only after a successful response. Returning from detail updates its page in place. */
internal class BangumiFollowLibrary(val owner: String?) {
    private val pages = linkedMapOf<Int, List<BangumiSeason>>()
    private var seasons = emptyList<BangumiSeason>()
    var mid: Long? = null
    var filter = FollowFilter()
    var failedPage: Int? = null
    var endReached = false
        private set
    val count get() = seasons.size
    val nextPage get() = pages.size + 1
    val loaded get() = pages.isNotEmpty()

    fun visible() = if (filter.active) seasons.filter(filter::accepts) else seasons

    fun pageOf(id: Long) = pages.entries.firstOrNull { (_, rows) -> rows.any { it.seasonId == id } }?.key

    fun applyPage(result: PagedResult<BangumiSeason>, reset: Boolean = false) {
        val page = result.page
        require(page in 1..nextPage && (!reset || page == 1))
        val appending = !reset && loaded && page == nextPage
        val previousCount = count
        if (reset) pages.clear()
        pages[page] = result.items
        if (result.pages > 0 && result.pages < pages.size) {
            pages.keys.removeAll { it > result.pages }
        } else if (page == 1 && result.items.isEmpty()) {
            pages.keys.removeAll { it > 1 }
        }
        seasons = pages.values.asSequence().flatten().distinctBy { it.seasonId }.toList()
        endReached = when {
            result.items.isEmpty() -> true
            result.pages > 0 -> pages.size >= result.pages
            // Without a total, a repeated page would otherwise trigger viewport fill indefinitely.
            appending -> count == previousCount
            reset -> false
            else -> endReached
        }
        if (reset || failedPage == page) failedPage = null
    }
}
