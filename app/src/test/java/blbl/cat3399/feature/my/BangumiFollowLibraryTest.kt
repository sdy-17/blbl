package blbl.cat3399.feature.my

import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.model.BangumiSeason
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BangumiFollowLibraryTest {
    private fun season(id: Int) = BangumiSeason(
        seasonId = id.toLong(), title = "第 $id 季", seasonTypeName = null, coverUrl = null, badge = null,
        badgeEp = null, progressText = null, totalCount = null, lastEpIndex = null, lastEpId = null,
        newestEpIndex = null, isFinish = null,
    )

    private fun page(pn: Int, rows: List<BangumiSeason> = ((pn - 1) * 15 + 1..pn * 15).map(::season), pages: Int = 4) =
        BiliApi.PagedResult(rows, pn, pages, pages * 15)

    private val library = BangumiFollowLibrary("mid:42").apply {
        applyPage(page(1))
        applyPage(page(2))
        applyPage(page(3))
    }

    @Test fun returnToTwentiethSeasonUpdatesProgressWithoutLosingLaterPages() {
        val anchor = FollowAnchor(20, 19)
        val progress = season(20).copy(lastEpIndex = 8)
        library.applyPage(page(2, listOf(progress) + page(2).items.filterNot { it.seasonId == 20L }))
        val rows = library.visible()
        assertEquals(2, library.pageOf(20))
        assertEquals(45, rows.size)
        assertEquals(15, anchor.resolve(rows))
        assertEquals(progress, rows[15])
        assertEquals(season(45), rows.last())
        assertEquals(4, library.nextPage)
        assertFalse(library.endReached)
    }

    @Test fun failedRefreshKeepsCursorAndOverlappingPagesDoNotDuplicateStableIds() {
        library.failedPage = 1
        assertEquals(4, library.nextPage)
        assertEquals(45, library.count)
        library.applyPage(page(4, listOf(season(45), season(46), season(46))))
        assertEquals(46, library.visible().size)
        assertTrue(library.endReached)
        library.applyPage(page(1))
        assertEquals(46, library.count)
        assertTrue(library.endReached)
        assertNull(library.failedPage)
        library.applyPage(page(1), reset = true)
        assertEquals(15, library.count)
        assertFalse(library.endReached)
        assertEquals(2, library.nextPage)
    }

    @Test fun anchorFallsBackToNearestRowWhenRemovedAndNeverBlocksAnEmptyList() {
        val anchor = FollowAnchor(20, 19)
        assertEquals(1, anchor.resolve(listOf(season(1), season(2))))
        assertNull(anchor.resolve(emptyList()))
        library.applyPage(page(1, listOf(season(1)), pages = 1))
        assertEquals(1, library.count)
        assertTrue(library.endReached)
        library.applyPage(page(1, emptyList(), pages = 0))
        assertEquals(0, library.count)
        assertTrue(library.endReached)
    }

    @Test fun multiWordTitleAndStatusCombineWithoutDiscardingUnmatchedPages() {
        val watched = season(1).copy(title = "TV　旅行日记", lastEpIndex = 2, newestEpIndex = 3, isFinish = false)
        val untouched = season(2).copy(title = "旅行日记 TV", progressText = "尚未观看", isFinish = true)
        library.applyPage(page(1, listOf(watched, untouched)))
        library.filter = FollowFilter("旅行  tv", FollowStatus.STARTED)
        assertEquals(listOf(watched), library.visible())
        library.filter = library.filter.copy(status = FollowStatus.UNSTARTED)
        assertEquals(listOf(untouched), library.visible())
        assertTrue(FollowStatus.AIRING.accepts(watched))
        assertTrue(FollowStatus.COMPLETED.accepts(untouched))
        assertFalse(FollowStatus.AIRING.accepts(season(3)))
        assertTrue(FollowStatus.NEW_EPISODES.accepts(watched))
        assertFalse(FollowStatus.NEW_EPISODES.accepts(watched.copy(newestEpIndex = 2)))
        assertFalse(FollowStatus.NEW_EPISODES.accepts(watched.copy(lastEpIndex = null)))
        assertTrue(FollowStatus.STARTED.accepts(season(3).copy(progressText = "看到第3话")))
        library.filter = FollowFilter()
        assertEquals(32, library.visible().size)
        assertEquals(4, library.nextPage)
    }

    @Test fun nextProfileStartsWithNoPrivateState() {
        library.mid = 42
        library.filter = FollowFilter("旅行")
        val other = BangumiFollowLibrary("mid:43")
        assertNull(other.mid)
        assertFalse(other.filter.active)
        assertFalse(other.loaded)
        assertTrue(other.visible().isEmpty())
        assertEquals(1, other.nextPage)
    }

    @Test fun unknownTotalStopsOnARepeatedPageButAllowsPartialOverlap() {
        val first = page(1, listOf(season(1), season(2)), pages = 0)
        library.applyPage(first, reset = true)
        library.applyPage(page(2, listOf(season(2), season(3)), pages = 0))
        assertFalse(library.endReached)
        library.applyPage(page(3, listOf(season(3), season(2)), pages = 0))
        assertEquals(3, library.count)
        assertTrue(library.endReached)
        library.applyPage(first)
        assertTrue(library.endReached)
        library.applyPage(first, reset = true)
        assertFalse(library.endReached)
    }

    private fun parse(data: String) = BiliApi.parseBangumiFollowList(JSONObject("""{"code":0,"data":$data}"""), 1, 15)

    @Test fun nestedProgressIsPassedToResumeAndTopLevelRemainsCompatible() {
        val result = parse("""{"list":[
            {"season_id":1,"last_ep_index":2,"progress":{"index_show":null,"last_ep_index":"7","last_ep_id":77}},
            {"season_id":2,"last_ep_index":3,"progress":{"last_ep_index":0,"last_epid":"22"}},
            {"season_id":3,"progress":"看到第9话"}
        ],"total":31}""")
        assertEquals(3, result.pages)
        assertEquals(7, result.items[0].lastEpIndex)
        assertEquals("看到第7话", result.items[0].progressText)
        assertEquals(77L, result.items[0].lastEpId)
        assertEquals(3, result.items[1].lastEpIndex)
        assertEquals(22L, result.items[1].lastEpId)
        assertEquals("看到第9话", result.items[2].progressText)
        assertNull(result.items[2].lastEpIndex)
    }

    @Test fun loginFailuresAndMalformedPagesAreNotEmptyLibraries() {
        val error = assertThrows(BiliApiException::class.java) {
            BiliApi.parseBangumiFollowList(JSONObject("""{"code":-101}"""), 1, 15)
        }
        assertEquals(-101, error.apiCode)
        assertThrows(BiliApiException::class.java) { BiliApi.parseBangumiFollowList(JSONObject(), 1, 15) }
        for (data in listOf("null", "{}", """{"list":null,"total":1}""", """{"list":"bad","total":0}""",
            """{"list":[],"total":1}""", """{"list":[{}]}""", """{"pn":2,"list":[]}""")) {
            assertThrows(IllegalStateException::class.java) { parse(data) }
        }
        for (data in listOf("""{"list":[]}""", """{"list":null,"total":0}""", """{"total":0}""")) {
            assertTrue(parse(data).items.isEmpty())
        }
    }
}
