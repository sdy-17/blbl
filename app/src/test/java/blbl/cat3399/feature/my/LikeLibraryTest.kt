package blbl.cat3399.feature.my

import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.feature.video.FeedDuration
import org.junit.Assert.*
import org.junit.Test

class LikeLibraryTest {
    private val first = VideoCard(
        bvid = "BV001", aid = 123, cid = 1, title = "旅行 北京", coverUrl = "", durationSec = 299,
        ownerName = "Amy", ownerMid = 88, ownerFace = null, view = 9, danmaku = null, pubDate = 200, pubDateText = null,
    )
    private val second = first.copy(bvid = "BV002", aid = 124, title = "旅行 上海", durationSec = 300, pubDate = 100, view = 12)
    private val unknown = first.copy(bvid = "BV003", aid = 125, title = "其他", durationSec = 0, pubDate = null, view = null)
    private val source = listOf(unknown, first, second)
    private val model = LikeLibrary("mid:1").apply { replace(source + second) }

    @Test fun queryAndDurationOnlyChangeTheVisibleQueue() {
        assertEquals(3, model.search.count)
        model.search.search("旅行 @amy BV00")
        assertEquals(listOf(first, second), model.visible())
        model.duration = FeedDuration.MEDIUM
        assertEquals(listOf(second), model.visible())
        model.search.search("UID:88 AV123")
        assertTrue(model.visible().isEmpty())
        assertTrue(model.canReset)
        model.duration = FeedDuration.SHORT
        assertEquals(listOf(first), model.visible())
        model.clearFilters()
        assertEquals(source, model.visible())
    }

    @Test fun originalOrderSurvivesSortingAndUnknownValuesGoLast() {
        model.order = LikeOrder.REVERSE
        assertEquals(source.reversed(), model.visible())
        for (order in listOf(LikeOrder.SHORTEST, LikeOrder.RECENT)) {
            model.order = order
            assertEquals(listOf(first, second, unknown), model.visible())
        }
        for (order in listOf(LikeOrder.LONGEST, LikeOrder.MOST_VIEWS)) {
            model.order = order
            assertEquals(listOf(second, first, unknown), model.visible())
        }
        model.order = LikeOrder.DEFAULT
        assertEquals(source, model.visible())
    }

    @Test fun ordinaryFailurePreservesCardsAndFiltersAndRefreshDoesNotReviveDismissal() {
        model.order = LikeOrder.REVERSE
        model.search.search("旅行")
        model.failed(null)
        assertEquals(LikeStatus.FAILED, model.status)
        assertEquals(listOf(second, first), model.visible())
        model.dismiss(first.stableKey())
        model.replace(source)
        assertEquals(LikeStatus.READY, model.status)
        assertEquals(listOf(second), model.visible())
        model.clearFilters()
        assertEquals(listOf(second, unknown), model.visible())
    }

    @Test fun loginAndVisibilityFailuresClearContentAndStaleSelections() {
        for (code in listOf(-101, 53013, -403)) {
            model.replace(source)
            model.search.search("@Amy")
            model.order = LikeOrder.MOST_VIEWS
            model.duration = FeedDuration.SHORT
            model.failed(code)
            assertEquals(if (code == -101) LikeStatus.LOGIN else LikeStatus.PRIVATE, model.status)
            assertEquals(0, model.search.count)
            assertEquals("", model.search.text)
            assertFalse(model.filtered)
            assertEquals(LikeOrder.DEFAULT, model.order)
        }
        assertEquals(LikeStatus.LOGIN, LikeLibrary(null).status)
    }
}
