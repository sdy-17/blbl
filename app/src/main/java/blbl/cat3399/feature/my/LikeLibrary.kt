package blbl.cat3399.feature.my

import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.feature.following.LoadedListSearch
import blbl.cat3399.feature.video.FeedDuration
import blbl.cat3399.feature.video.VideoCardVisibilityFilter

internal enum class LikeOrder(val label: String) {
    DEFAULT("默认顺序"), REVERSE("倒序"), SHORTEST("时长最短"), LONGEST("时长最长"),
    RECENT("最新发布"), MOST_VIEWS("播放最多");

    fun arrange(cards: List<VideoCard>): List<VideoCard> = when (this) {
        DEFAULT -> cards
        REVERSE -> cards.asReversed()
        SHORTEST -> cards.sortedBy { it.durationSec.takeIf { seconds -> seconds > 0 } ?: Int.MAX_VALUE }
        LONGEST -> cards.sortedByDescending { it.durationSec }
        RECENT -> cards.sortedByDescending { it.pubDate }
        MOST_VIEWS -> cards.sortedByDescending { it.view }
    }
}

internal enum class LikeStatus { INITIAL, READY, FAILED, LOGIN, PRIVATE }

/** A new account gets a new instance. In-flight callbacks must still own this exact instance. */
internal class LikeLibrary(val owner: String?) {
    val search = LoadedListSearch.videos()
    var order = LikeOrder.DEFAULT
    var duration = FeedDuration.ANY
    private val dismissed = hashSetOf<String>()
    var status = if (owner == null) LikeStatus.LOGIN else LikeStatus.INITIAL
        private set

    val filtered get() = search.active || duration != FeedDuration.ANY
    val canReset get() = filtered && search.count > 0

    fun replace(cards: List<VideoCard>) {
        search.reset()
        search.append(VideoCardVisibilityFilter.filterVisibleFresh(cards, dismissed))
        status = LikeStatus.READY
    }

    fun failed(code: Int?) {
        status = when (code) {
            -101 -> LikeStatus.LOGIN
            53013, -403 -> LikeStatus.PRIVATE
            else -> LikeStatus.FAILED
        }
        if (status == LikeStatus.FAILED) return
        search.reset(clearQuery = true)
        dismissed.clear()
        duration = FeedDuration.ANY
        order = LikeOrder.DEFAULT
    }

    fun dismiss(key: String) {
        dismissed.add(key)
        search.remove { it.stableKey() == key }
    }

    fun clearFilters() {
        search.search("")
        duration = FeedDuration.ANY
    }

    fun visible(): List<VideoCard> {
        val source = search.visible
        return order.arrange(if (duration == FeedDuration.ANY) source else source.filter { duration.includes(it.durationSec) })
    }
}
