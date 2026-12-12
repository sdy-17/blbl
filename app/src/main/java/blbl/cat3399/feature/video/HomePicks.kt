package blbl.cat3399.feature.video

import blbl.cat3399.core.model.VideoCard

/** Quick filters are local to this page and never rewrite the account's permanent rules. */
internal enum class FeedDuration {
    ANY, SHORT, MEDIUM, LONG, FEATURE;

    fun includes(seconds: Int): Boolean = when (this) {
        ANY -> true
        SHORT -> seconds in 1 until 300
        MEDIUM -> seconds in 300 until 1200
        LONG -> seconds in 1200 until 3600
        FEATURE -> seconds >= 3600
    }
}

internal enum class PickChange { ADDED, REMOVED, FULL, UNPLAYABLE }

/** One ephemeral list per page. Store cards rather than grid positions so refreshes cannot retarget a pick. */
internal class HomePicks {
    private val picks = ArrayList<VideoCard>()
    private val orders = HashMap<String, Int>()
    private var profile: String? = null
    var editing = false
    var duration = FeedDuration.ANY
    val size get() = picks.size
    val seconds get() = picks.sumOf { it.durationSec.coerceAtLeast(0).toLong() }
    val hasUnknownDuration get() = picks.any { it.durationSec <= 0 }

    fun matches(owner: String): Boolean = profile == owner

    fun attach(owner: String): Boolean {
        if (profile == owner) return false
        val changed = profile != null
        profile = owner
        clear()
        duration = FeedDuration.ANY
        return changed
    }

    fun snapshot(): List<VideoCard> = picks.toList()

    fun number(card: VideoCard): Int? = if (orders.isEmpty()) null else orders[card.stableKey()]

    // Buttons refer to a card by key. Positions can change while the queue is open.
    fun indexOf(key: String): Int = (orders[key] ?: 0) - 1

    fun move(key: String, toIndex: Int): Boolean {
        val from = indexOf(key)
        if (from < 0 || toIndex !in picks.indices || from == toIndex) return false
        picks.add(toIndex, picks.removeAt(from))
        reindex()
        return true
    }

    fun remove(key: String): Boolean {
        val index = indexOf(key)
        if (index < 0) return false
        picks.removeAt(index)
        reindex()
        return true
    }

    fun retain(accepts: (VideoCard) -> Boolean): Boolean =
        picks.retainAll(accepts).also { if (it) reindex() }

    private fun reindex() {
        orders.clear()
        picks.forEachIndexed { index, card -> orders[card.stableKey()] = index + 1 }
    }

    fun toggle(card: VideoCard): PickChange {
        if (card.bvid.isBlank() && (card.aid ?: 0) <= 0) return PickChange.UNPLAYABLE
        val id = card.stableKey()
        if (remove(id)) return PickChange.REMOVED
        if (size >= LIMIT) return PickChange.FULL
        picks.add(card)
        orders[id] = size
        return PickChange.ADDED
    }

    fun clear() {
        picks.clear()
        orders.clear()
        editing = false
    }

    companion object {
        const val SOURCE = "HomePicks"
        const val LIMIT = 60
    }
}

/** The retry target matters when the screen retains old cards while replacing a failed first page. */
internal enum class GridAction {
    NONE, REFRESH, MORE, RETRY_REFRESH, RETRY_PAGE, CLEAR_DURATION;

    companion object {
        fun afterPage(count: Int, added: Int, end: Boolean, limited: Boolean) = when {
            added > 0 -> NONE
            !end -> MORE
            count > 0 -> NONE
            limited -> CLEAR_DURATION
            else -> REFRESH
        }
    }
}
