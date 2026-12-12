package blbl.cat3399.feature.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultPageTest {
    private fun query() = SearchState().apply { submit("音乐") }

    private fun SearchState.key(tab: SearchTab = SearchTab.Video) =
        resultKey(tab.index, "profile-a", privateViewing = false)

    private fun committed(key: SearchResultKey, next: Int = 5, end: Boolean = false): SearchResultPage {
        val page = SearchResultPage()
        assertFalse(page.beginRefresh(key))
        page.paging.resetTo(next, end)
        assertTrue(page.commit(key, page.paging.snapshot().generation))
        return page
    }

    @Test fun failedRefreshKeepsOldCursorForPlaybackAndPagination() {
        val key = query().key()
        for (end in listOf(false, true)) {
            val page = committed(key, end = end)
            assertTrue(page.beginRefresh(key))
            assertTrue(page.refreshing)
            assertEquals(1, page.paging.snapshot().nextKey)
            assertEquals(5, page.visibleCursor().nextKey)
            assertEquals(end, page.visibleCursor().endReached)
            page.abort(page.paging.snapshot().generation, failed = true)
            assertFalse(page.refreshing)
            assertTrue(page.refreshFailed)
            assertTrue(page.hasMemory)
            assertEquals(5, page.paging.snapshot().nextKey)
            assertEquals(end, page.paging.snapshot().endReached)
        }
    }

    @Test fun failedFirstLoadAndCanceledRefreshHaveDifferentRetryState() {
        val key = query().key()
        val empty = SearchResultPage()
        assertFalse(empty.beginRefresh(key))
        empty.abort(empty.paging.snapshot().generation, failed = true)
        assertFalse(empty.hasMemory)
        assertTrue(empty.refreshFailed)
        val page = committed(key)
        page.beginRefresh(key)
        page.abort(page.paging.snapshot().generation, failed = false)
        assertFalse(page.refreshFailed)
        assertTrue(page.matches(key))
        assertEquals(5, page.paging.snapshot().nextKey)
    }

    @Test fun olderFailureCannotUndoNewRefreshOrEraseNewCursor() {
        val key = query().key()
        val page = committed(key)
        page.beginRefresh(key)
        val first = page.paging.snapshot().generation
        page.beginRefresh(key)
        val second = page.paging.snapshot().generation
        assertFalse(page.commit(key, first))
        page.abort(first, failed = true)
        assertTrue(page.refreshing)
        assertEquals(5, page.visibleCursor().nextKey)
        page.abort(second, failed = true)
        assertEquals(5, page.visibleCursor().nextKey)
        assertTrue(page.beginRefresh(key))
        page.paging.resetTo(2, false)
        assertTrue(page.commit(key, page.paging.snapshot().generation))
        page.abort(first, failed = true)
        assertEquals(2, page.visibleCursor().nextKey)
        assertFalse(page.refreshFailed)
    }

    @Test fun changedQueryAccountPrivacyTabOrFiltersNeverInheritOldCursor() {
        val state = query()
        val key = state.key()
        state.videoPreset = VideoSearchPreset(days = 7)
        val changed = listOf(
            state.key(), key.copy(profile = "profile-b"), key.copy(keyword = "影视"),
            key.copy(privateViewing = true), state.key(SearchTab.User),
            key.copy(video = VideoSearchPreset(order = VideoOrder.PubDate)),
        )
        for (next in changed) {
            val page = committed(key)
            assertFalse(page.beginRefresh(next))
            page.abort(page.paging.snapshot().generation, failed = true)
            assertFalse(page.hasMemory)
            assertEquals(1, page.paging.snapshot().nextKey)
        }
    }

    @Test fun inactiveTabDoesNotInheritOtherSortAndAccountResetInvalidatesAllJobs() {
        val state = query()
        val userKey = state.key(SearchTab.User)
        state.videoPreset = VideoSearchPreset(days = 7)
        assertEquals(userKey, state.key(SearchTab.User))
        state.currentUserOrder = UserOrder.Fans
        assertFalse(userKey == state.key(SearchTab.User))
        val page = state.resultPage(SearchTab.Video.index)
        val key = state.key()
        page.beginRefresh(key)
        val old = page.paging.snapshot().generation
        state.loadedBvids.add("BV1")
        state.rememberFocusedResultPosition(SearchTab.Video.index, 42)
        state.discardResultPages(clearKeyword = true)
        assertFalse(page.commit(key, old))
        assertTrue(state.committedQuery.isEmpty())
        assertTrue(state.loadedBvids.isEmpty())
        assertEquals(null, state.focusedResultPositionForTab(SearchTab.Video.index))
        assertFalse(page.hasMemory)
        assertFalse(page.refreshing)
    }
}
