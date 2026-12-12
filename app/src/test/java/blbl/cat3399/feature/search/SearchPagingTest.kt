package blbl.cat3399.feature.search

import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.VideoSearchFilters
import blbl.cat3399.core.paging.appliedOrNull
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPagingTest {
    @Test
    fun presetRetainsKeywordAndFiltersIncludingColonInKeyword() {
        val preset = VideoSearchPreset(VideoOrder.PubDate, duration = 2, tid = 36, days = 7)
        val keyword = "剪辑: 4:3"
        val encoded = preset.encode(keyword)
        assertEquals(keyword to preset, VideoSearchPreset.decode(encoded))
        assertNull(VideoSearchPreset.decode("pubdate:1:36:7: "))
        assertNull(VideoSearchPreset.decode("pubdate:66:36:7:剪辑"))
        assertNull(VideoSearchPreset.decode("pubdate:1:1005:7:剪辑"))
        assertNull(VideoSearchPreset.decode("bad"))
    }

    @Test
    fun defaultRequestUnchangedAndPublishRangeIsFrozen() {
        assertTrue(VideoSearchFilters().parameters().isEmpty())
        val filter = VideoSearchFilters(duration = 2, tid = 36, days = 7, untilSec = 1_000_000L)
        assertEquals(mapOf("duration" to "2", "tids" to "36", "pubtime_begin_s" to "395200", "pubtime_end_s" to "1000000"), filter.parameters())
    }

    @Test
    fun tabsKeepTheirOwnProgressWhileARequestFinishesOffscreen() = runTest {
        val state = SearchState()
        val tab = SearchTab.Bangumi.index
        state.currentTabIndex = tab
        val paging = state.pagingForTab(tab)
        state.setRefreshing(tab, true)
        val result = paging.loadNextPage(
            isRefresh = true,
            fetch = { page ->
                state.currentTabIndex = SearchTab.Media.index
                fetchDistinctSearchPage(page, emptySet<Long>(), { it }) { BiliApi.PagedResult(listOf(7L), it, 4, 4) }
            },
            reduce = { _, update -> update },
        )
        assertEquals(listOf(7L), result.appliedOrNull()?.items)
        assertTrue(state.isRefreshing(tab))
        assertFalse(state.isRefreshing(state.currentTabIndex))
        assertEquals(2, state.bangumiPaging.snapshot().nextKey)
        assertEquals(1, state.mediaPaging.snapshot().nextKey)
    }

    @Test
    fun duplicatePagesAreSkippedButWorkPerRequestIsBounded() = runTest {
        val first = fetchDistinctSearchPage(2, setOf(1), { it }) { page ->
            BiliApi.PagedResult(if (page == 2) listOf(1) else listOf(1, 2, 2), page, 3, 3)
        }
        assertEquals(listOf(2), first.items)
        assertEquals(4, first.nextKey)
        assertTrue(first.endReached)
        val repeated = fetchDistinctSearchPage(2, setOf(1), { it }) { page ->
            check(page < 5)
            BiliApi.PagedResult(listOf(1), page, 100, 100)
        }
        assertTrue(repeated.items.isEmpty())
        assertEquals(5, repeated.nextKey)
        assertFalse(repeated.endReached)
    }
}
