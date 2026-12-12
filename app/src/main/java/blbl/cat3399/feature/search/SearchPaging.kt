package blbl.cat3399.feature.search

import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.paging.PagedGridStateMachine

internal data class SearchResultKey(
    val profile: String,
    val privateViewing: Boolean,
    val keyword: String,
    val tab: SearchTab,
    val video: VideoSearchPreset? = null,
    val live: LiveOrder? = null,
    val user: UserOrder? = null,
)

/** Keep the visible cards' cursor available to playback while a replacement page is in flight. */
internal class SearchResultPage {
    val paging = PagedGridStateMachine(initialKey = 1)
    private var committed: SearchResultKey? = null
    private var retained: PagedGridStateMachine.State<Int>? = null
    var refreshFailed = false
        private set
    var refreshing = false

    val hasMemory get() = committed != null
    fun matches(key: SearchResultKey) = committed == key
    fun visibleCursor() = retained ?: paging.snapshot()

    fun reset() {
        paging.reset()
        committed = null
        retained = null
        refreshFailed = false
        refreshing = false
    }

    /** Invalidate older fetches immediately, but wait for the replacement before dropping the rows. */
    fun beginRefresh(key: SearchResultKey): Boolean {
        val keep = matches(key)
        val previous = if (keep) visibleCursor() else null
        reset()
        if (keep) committed = key
        retained = previous
        refreshing = true
        return keep
    }

    fun commit(key: SearchResultKey, generation: Long): Boolean {
        if (generation != paging.snapshot().generation) return false
        retained = null
        committed = key
        if (refreshing) refreshFailed = false
        refreshing = false
        return true
    }

    fun abort(generation: Long, failed: Boolean) {
        if (generation != paging.snapshot().generation || !refreshing) return
        val saved = retained
        retained = null
        refreshing = false
        refreshFailed = failed
        paging.resetTo(saved?.nextKey ?: 1, saved?.endReached ?: false)
    }
}

/** Overlapping search pages are common when ranking changes between requests. */
internal suspend fun <Item, Id> fetchDistinctSearchPage(
    firstPage: Int,
    loaded: Set<Id>,
    idOf: (Item) -> Id,
    fetch: suspend (Int) -> BiliApi.PagedResult<Item>,
): PagedGridStateMachine.Update<Int, Item> {
    var page = firstPage
    while (true) {
        val result = fetch(page)
        val seen = HashSet<Id>(result.items.size)
        val items = result.items.filter { item ->
            val id = idOf(item)
            id !in loaded && seen.add(id)
        }
        val end = result.items.isEmpty() || (result.pages > 0 && page >= result.pages)
        if (items.isNotEmpty() || end || page - firstPage >= 2) {
            // A user can still request another page after this bounded scan.
            return PagedGridStateMachine.Update(items, page + 1, endReached = end)
        }
        page++
    }
}
