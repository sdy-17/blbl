package blbl.cat3399.feature.my

import blbl.cat3399.core.api.BiliApi.HasMorePage
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.feature.video.VideoCardVisibilityFilter

/** The loaded identities and their next page always describe the same visible list. */
internal class FavoritePages {
    private val keys = HashSet<String>()
    private var deletes = 0
    var next = 1
        private set
    var endReached = false
        private set

    fun remove(key: String): Boolean {
        if (!keys.remove(key)) return false
        // The first removal, and every page of removals after it, moves the server boundary.
        if (!endReached && deletes++ % PAGE_SIZE == 0) next = (next - 1).coerceAtLeast(1)
        return true
    }

    suspend fun load(fetch: suspend (Int) -> HasMorePage<VideoCard>?): List<VideoCard>? {
        if (endReached) return null
        var page = next
        while (true) {
            val result = fetch(page) ?: return null
            check(result.page == page) { "wrong_favorites_page" }
            val visible = VideoCardVisibilityFilter.filterVisibleFresh(result.items, keys)
            page++
            if (visible.isEmpty() && result.hasMore && page - next < 3) continue
            visible.forEach { keys.add(it.stableKey()) }
            next = page
            endReached = !result.hasMore
            deletes = 0
            return visible
        }
    }

    companion object {
        const val PAGE_SIZE = 20
    }
}
