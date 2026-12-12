package blbl.cat3399.feature.my

import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.ui.stableRowId
import kotlin.math.ceil
import kotlin.random.Random

internal enum class WatchLoadState {
    INITIAL, READY, FAILED, LOGIN_REQUIRED;

    fun emptyAction(hasFilteredItems: Boolean): WatchEmptyAction? = when (this) {
        INITIAL -> null
        LOGIN_REQUIRED -> WatchEmptyAction.LOGIN
        FAILED -> WatchEmptyAction.RETRY
        READY -> if (hasFilteredItems) WatchEmptyAction.CLEAR_FILTERS else WatchEmptyAction.REFRESH
    }
}

internal enum class WatchEmptyAction { LOGIN, RETRY, CLEAR_FILTERS, REFRESH }

/** Keep a surviving video focused, or choose the nearest slot after deletion or replanning. */
internal fun List<VideoCard>.watchFocusPosition(previousKey: String?, previousPosition: Int): Int? {
    if (isEmpty()) return null
    if (previousKey != null) indexOfFirst { it.stableKey() == previousKey }.takeIf { it >= 0 }?.let { return it }
    return previousPosition.coerceIn(indices)
}

internal fun List<VideoCard>.continuePosition(card: VideoCard): Int =
    indexOfFirst { it.stableKey() == card.stableKey() && it.cid == card.cid && it.epId == card.epId }

internal enum class WatchFilter(val label: String, val minutes: Int = 0) {
    ALL("全部"), UNFINISHED("没看完"), UNSTARTED("未开始"), SHORT("15 分钟内看完", 15),
    HALF_HOUR("30 分钟内看完", 30), FINISHED("已看完");

    fun accepts(card: VideoCard, speed: Float, allowResume: Boolean = true): Boolean = when (this) {
        ALL -> true
        UNFINISHED -> !card.progressFinished && (card.progressSec ?: 0L) > 0L
        UNSTARTED -> !card.progressFinished && (card.progressSec ?: 0L) <= 0L
        FINISHED -> card.progressFinished
        else -> !card.progressFinished && card.remainingSeconds(speed, allowResume)?.let { it in 1L..minutes * 60L } == true
    }
}

internal fun VideoCard.remainingSeconds(speed: Float, allowResume: Boolean = true): Long? {
    if (durationSec <= 0) return null
    val position = if (allowResume) (historyPositionMs() ?: 0L) / 1000L else 0L
    val remaining = durationSec.toLong() - position
    return ceil(remaining / (speed.takeIf { it > 0 && it.isFinite() } ?: 1f).toDouble()).toLong()
}

internal fun continueWatching(history: List<VideoCard>, speed: Float): List<VideoCard> =
    history.asSequence()
        .filter { it.bvid.isNotBlank() || (it.aid ?: 0L) > 0L }
        // The newest entry wins even when it was completed, so an older episode cannot resurface.
        .distinctBy { it.seasonId?.takeIf { id -> id > 0 }?.let { id -> "season:$id" } ?: it.stableKey() }
        .filter { it.historyPositionMs() != null }
        .take(6)
        .map { card ->
            val remaining = card.remainingSeconds(speed)
            val note = remaining?.let { "剩 ${(it + 59) / 60} 分钟" }
            card.copy(pubDateText = listOfNotNull(note, card.pubDateText ?: card.ownerName.takeIf(String::isNotBlank)).joinToString(" · "))
        }.toList()

internal enum class WatchOrder(val label: String) {
    ORIGINAL("默认顺序"), REVERSE("倒序"), SHORTEST("剩余时间最短"), RANDOM("随机排序");

    fun arrange(cards: List<VideoCard>, speed: Float, seed: Int, allowResume: Boolean = true): List<VideoCard> = when (this) {
        ORIGINAL -> cards
        REVERSE -> cards.asReversed()
        SHORTEST -> cards.sortedBy {
            if (it.progressFinished) Long.MAX_VALUE else it.remainingSeconds(speed, allowResume) ?: Long.MAX_VALUE
        }
        // Rank each identity independently so removing or inserting a video never reshuffles its neighbors.
        RANDOM -> cards.map { card ->
            Random(card.stableKey().stableRowId() xor seed.toLong()).nextLong() to card
        }.sortedWith(compareBy<Pair<Long, VideoCard>> { it.first }.thenBy { it.second.stableKey() })
            .map { it.second }
    }
}
