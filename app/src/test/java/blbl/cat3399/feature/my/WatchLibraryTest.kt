package blbl.cat3399.feature.my

import blbl.cat3399.core.model.VideoCard
import org.junit.Assert.*
import org.junit.Test

class WatchLibraryTest {
    private val video = VideoCard(
        bvid = "BV1xx411c7mD", cid = 11L, title = "测试", coverUrl = "", durationSec = 1500,
        ownerName = "UP", ownerFace = null, view = null, danmaku = null, pubDate = null,
        pubDateText = null, progressSec = 150L,
    )

    @Test
    fun durationUsesRemainingTimeAtPlaybackSpeedWithoutRoundingDown() {
        assertTrue(WatchFilter.SHORT.accepts(video, 1.5f))
        assertFalse(WatchFilter.SHORT.accepts(video.copy(progressSec = 149), 1.5f))
        assertFalse(WatchFilter.SHORT.accepts(video, 1f))
        assertTrue(WatchFilter.HALF_HOUR.accepts(video, 1f))
        assertEquals(1350L, video.remainingSeconds(Float.NaN))
        assertNull(video.copy(durationSec = 0).remainingSeconds(2f))
    }

    @Test
    fun sortKeepsUnknownDurationsLastAndShuffleSurvivesRefresh() {
        val short = video.copy(bvid = "short", durationSec = 160)
        val unknown = video.copy(bvid = "unknown", durationSec = 0)
        val input = listOf(unknown, video, short)
        assertEquals(listOf(short, video, unknown), WatchOrder.SHORTEST.arrange(input, 1f, 2))
        assertEquals(input.reversed(), WatchOrder.REVERSE.arrange(input, 1f, 2))
        val ids = WatchOrder.RANDOM.arrange(input, 1f, 42).map { it.bvid }
        val updated = input.map { it.copy(progressSec = 2) }
        assertEquals(ids, WatchOrder.RANDOM.arrange(updated, 1f, 42).map { it.bvid })
        assertEquals(input.map { it.bvid }.toSet(), ids.toSet())
    }

    @Test
    fun seededShuffleKeepsNeighborsAfterDeletionInsertionAndServerReorder() {
        val source = (1..24).map { video.copy(bvid = "BV$it") }
        val order = WatchOrder.RANDOM.arrange(source, 1f, seed = 19)
        val survivors = source.filterIndexed { index, _ -> index % 3 != 0 }
        val refreshed = listOf(video) + survivors.reversed().map { it.copy(progressSec = 400) }
        assertEquals(
            order.filter { it in survivors }.map { it.bvid },
            WatchOrder.RANDOM.arrange(refreshed, 1f, seed = 19).filterNot { it == video }.map { it.bvid },
        )
        assertNotEquals(order, WatchOrder.RANDOM.arrange(source, 1f, seed = 20))
    }

    @Test
    fun emptyStateDoesNotClearFiltersOnFailureOrLogin() {
        assertNull(WatchLoadState.INITIAL.emptyAction(hasFilteredItems = false))
        assertEquals(WatchEmptyAction.LOGIN, WatchLoadState.LOGIN_REQUIRED.emptyAction(hasFilteredItems = true))
        assertEquals(WatchEmptyAction.RETRY, WatchLoadState.FAILED.emptyAction(hasFilteredItems = true))
        assertEquals(WatchEmptyAction.CLEAR_FILTERS, WatchLoadState.READY.emptyAction(hasFilteredItems = true))
        assertEquals(WatchEmptyAction.REFRESH, WatchLoadState.READY.emptyAction(hasFilteredItems = false))
    }

    @Test
    fun focusFollowsTheCardThenItsNearestReplacementOrEmptyAction() {
        val first = video.copy(bvid = "first")
        val last = video.copy(bvid = "last")
        val key = video.stableKey()
        assertEquals(2, listOf(first, last, video).watchFocusPosition(key, 1))
        assertEquals(1, listOf(first, last).watchFocusPosition(key, 1))
        assertEquals(1, listOf(first, last).watchFocusPosition(key, 2))
        assertEquals(0, listOf(last).watchFocusPosition(key, 0))
        assertEquals(0, listOf(last).watchFocusPosition(null, -1))
        assertNull(emptyList<VideoCard>().watchFocusPosition(key, 0))
    }

    @Test
    fun restartAfterARefreshFindsTheSameEpisodeAndPartAtItsNewPosition() {
        val selected = video.copy(epId = 7)
        val wrongParts = listOf(selected.copy(cid = 12), selected.copy(epId = 8))
        assertEquals(-1, wrongParts.continuePosition(selected))
        assertEquals(2, (wrongParts + selected.copy(progressSec = 700)).continuePosition(selected))
    }

    @Test
    fun unstartedAndFinishedDoNotOverlap() {
        val fresh = video.copy(progressSec = null)
        val done = fresh.copy(progressFinished = true)
        assertTrue(WatchFilter.UNSTARTED.accepts(fresh, 1f))
        assertFalse(WatchFilter.UNFINISHED.accepts(fresh, 1f))
        assertFalse(WatchFilter.UNSTARTED.accepts(done, 1f))
        assertTrue(WatchFilter.FINISHED.accepts(done, 1f))
        assertFalse(WatchFilter.HALF_HOUR.accepts(done, 2f))
    }

    @Test
    fun latestEpisodeWinsEvenIfItWasCompleted() {
        val latest = video.copy(seasonId = 42, progressFinished = true)
        val old = video.copy(seasonId = 42, bvid = "older", cid = 3)
        assertTrue(continueWatching(listOf(latest, old), 1f).isEmpty())
        assertEquals(3L, continueWatching(listOf(old, latest), 1f).single().cid)
    }

    @Test
    fun resumeThresholdsMatchPlayerAndPreserveLatestPart() {
        val result = continueWatching(listOf(
            video.copy(bvid = "too-early", progressSec = 4),
            video.copy(bvid = "credits", progressSec = 1490),
            video.copy(bvid = "", aid = null),
            video.copy(progressSec = 5), video.copy(cid = 12),
        ), 1f)
        assertEquals(11L, result.single().cid)
        assertEquals(5L, result.single().progressSec)
    }

    @Test
    fun keepsOnlySixRecentVideosAndDisplaysMinutesAtSelectedSpeed() {
        val result = continueWatching((1..20).map { video.copy(bvid = it.toString()) }, 1.5f)
        assertEquals((1..6).map(Int::toString), result.map { it.bvid })
        assertEquals("剩 15 分钟 · UP", result.first().pubDateText)
    }
}
