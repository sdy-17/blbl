package blbl.cat3399.feature.my

import blbl.cat3399.core.api.BiliApi.HasMorePage
import blbl.cat3399.core.api.BiliApi.HistoryCursor
import blbl.cat3399.core.api.BiliApi.HistoryPage
import blbl.cat3399.core.model.HistoryEntry
import blbl.cat3399.core.model.VideoCard
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LibraryPagingTest {
    private val card = VideoCard(
        bvid = "BV001", cid = null, title = "风光", coverUrl = "", durationSec = 30,
        ownerName = "作者", ownerFace = null, view = null, danmaku = null, pubDate = null, pubDateText = null,
    )
    private val other = card.copy(bvid = "BV002", title = "游戏")
    private val cursor = HistoryCursor(12L, "archive", 20L)
    private val next = cursor.copy(max = 8L)
    private val video = HistoryEntry.Video(card)
    private val second = HistoryEntry.Video(other)

    @Test fun failedOrAbortedHistoryScanLeavesRowsAndCursorAvailableToRetry() = runTest {
        val feed = HistoryFeed()
        val all = HistoryFilter()
        feed.load(true, { all }) { HistoryPage(listOf(video), cursor) }
        val failure = runCatching {
            feed.load(false, { all }) {
                if (it == cursor) HistoryPage(listOf(video), next) else error("offline")
            }
        }
        assertTrue(failure.isFailure)
        assertNull(feed.load(false, { all }) { null })
        assertEquals(listOf(video), feed.library.visible(all))
        assertEquals(cursor, feed.paging.snapshot().nextKey)
        assertFalse(feed.paging.snapshot().isLoading)
        assertEquals(setOf<HistoryCursor?>(null), feed.seenCursors())
        assertEquals(listOf(second), feed.load(false, { all }) {
            assertEquals(cursor, it)
            HistoryPage(listOf(video, second), cursor)
        })
        assertTrue(feed.paging.snapshot().endReached)
    }

    @Test fun deletionDuringFilteredRefreshCannotReappearAndClearingSearchRestoresScannedRows() = runTest {
        val feed = HistoryFeed()
        val result = feed.load(true, { HistoryFilter("游戏") }) {
            if (it == null) HistoryPage(listOf(video), cursor)
            else {
                feed.library.remove(video.stableKey())
                HistoryPage(listOf(second, second), null)
            }
        }
        assertEquals(listOf(second), result)
        assertEquals(listOf(second), feed.library.visible(HistoryFilter()))
    }

    @Test fun failedFavoriteScanDoesNotAdvanceTheBoundaryOrForgetLoadedKeys() = runTest {
        val pages = FavoritePages()
        assertEquals(listOf(card), pages.load { HasMorePage(listOf(card), it, true, 3) })
        assertTrue(runCatching {
            pages.load { if (it == 2) HasMorePage(listOf(card), it, true, 3) else error("offline") }
        }.isFailure)
        assertNull(pages.load { null })
        assertEquals(2, pages.next)
        assertFalse(pages.endReached)
        assertEquals(listOf(other), pages.load {
            assertEquals(2, it)
            HasMorePage(listOf(card, other), it, false, 2)
        })
        assertTrue(pages.endReached)
        assertNull(pages.load { error("already complete") })
        assertTrue(FavoritePages().load { HasMorePage(emptyList(), it, false, 0) }!!.isEmpty())
    }

    @Test fun deletionRechecksBoundaryAndDuplicateOnlyBatchesHaveAThreePageBudget() = runTest {
        val pages = FavoritePages()
        pages.load { HasMorePage(listOf(card, other), it, true, 8) }
        assertTrue(pages.remove(card.stableKey()))
        assertFalse(pages.remove(card.stableKey()))
        assertEquals(1, pages.next)
        val scanned = mutableListOf<Int>()
        assertTrue(pages.load {
            scanned += it
            HasMorePage(listOf(other), it, true, 8)
        }!!.isEmpty())
        assertEquals(listOf(1, 2, 3), scanned)
        assertEquals(4, pages.next)
        assertFalse(pages.endReached)
    }
}
