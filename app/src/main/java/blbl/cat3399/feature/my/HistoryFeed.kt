package blbl.cat3399.feature.my

import blbl.cat3399.core.api.BiliApi.HistoryCursor
import blbl.cat3399.core.api.BiliApi.HistoryPage
import blbl.cat3399.core.model.HistoryEntry
import blbl.cat3399.core.paging.PagedGridStateMachine
import blbl.cat3399.core.paging.appliedOrNull

/** Keep rows, cursor, deduplication and deletion state together until a whole refresh succeeds. */
internal class HistoryFeed {
    val library = HistoryLibrary()
    val paging = PagedGridStateMachine<HistoryCursor?>(initialKey = null)
    private val visited = HashSet<HistoryCursor?>()

    fun seenCursors() = HashSet(visited)

    suspend fun load(
        refresh: Boolean,
        filter: () -> HistoryFilter,
        fetch: suspend (HistoryCursor?) -> HistoryPage?,
    ): List<HistoryEntry>? {
        val scanned = HashSet<HistoryCursor?>()
        val activeFilter = filter()
        val result = paging.loadNextPage(
            isRefresh = refresh,
            fetch = next@{ cursor ->
                var key = cursor
                val batch = linkedMapOf<String, HistoryEntry>()
                do {
                    scanned.add(key)
                    val page = fetch(key) ?: return@next null
                    var found = false
                    for (entry in page.items) {
                        val id = entry.stableKey()
                        if (library.contains(id) || id in batch) continue
                        batch[id] = entry
                        if (!found && activeFilter.accepts(entry)) found = true
                    }
                    key = page.cursor?.takeIf { it !in scanned && it !in visited }
                } while (!found && key != null && scanned.size < 3 && filter() == activeFilter)
                HistoryPage(batch.values.toList(), key)
            },
            reduce = { _, page ->
                PagedGridStateMachine.Update(page.items, page.cursor, page.cursor == null)
            },
        ).appliedOrNull() ?: return null
        visited.addAll(scanned)
        return library.append(result.items, filter())
    }
}
