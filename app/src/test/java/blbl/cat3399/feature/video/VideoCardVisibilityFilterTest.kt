package blbl.cat3399.feature.video

import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.feature.player.PlayerPlaylistItem
import blbl.cat3399.feature.player.VideoCardPlaylistPage
import blbl.cat3399.feature.player.buildFreshVideoCardPlaylistContinuation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCardVisibilityFilterTest {
    private fun card(id: String) = VideoCard(
        bvid = id, cid = null, title = "Kotlin TV", coverUrl = "", durationSec = 60,
        ownerName = "UP", ownerFace = null, ownerMid = 31L, view = null, danmaku = null,
        pubDate = null, pubDateText = null,
    )

    @Test
    fun hidingIsReversibleAndDoesNotHidePersonalListItems() {
        val first = card("a")
        val second = card("b")
        val rules = RecommendationRules().hide(first)
        val cards = listOf(first, second)
        assertEquals(listOf(second), cards.filter(rules::accepts))
        assertEquals(cards, VideoCardVisibilityFilter.filterVisibleFresh(cards, emptySet()))
        assertTrue(rules.copy(videos = emptyMap()).accepts(first))
        assertNotEquals(RecommendationFilters.key("mid:1"), RecommendationFilters.key("mid:2"))
        assertNotEquals(RecommendationFilters.key("mid:1"), RecommendationFilters.key(null))
    }

    @Test
    fun filterVisibleFreshExcludesLoadedAndPageDuplicates() {
        val first = card("a")
        val second = card("b")
        val third = card("c")
        val fresh = VideoCardVisibilityFilter.filterVisibleFresh(
            listOf(first, second, second, third), setOf(first.stableKey()),
        )
        assertEquals(listOf(second, third), fresh)
    }

    @Test
    fun rulesUseUidAndCaseInsensitiveKeywordsAndKeepUnknownDurations() {
        val first = card("a")
        val rules = RecommendationRules(minimumSeconds = 60)
        val blocked = rules.blockCreator(first)
        assertTrue(blocked.accepts(first.copy(ownerMid = 99L)))
        assertFalse(blocked.accepts(first.copy(ownerName = "new")))
        assertTrue(rules.accepts(first))
        assertTrue(rules.accepts(first.copy(durationSec = 0)))
        assertFalse(rules.accepts(first.copy(durationSec = 59)))
        val keywordRules = rules.addKeyword("  kotlin ").addKeyword("KotLin").addKeyword("")
        assertEquals(1, keywordRules.keywords.size)
        assertFalse(keywordRules.accepts(first))
    }

    @Test
    fun minimumViewsIsInclusiveAndAllowsUnknownCounts() {
        val rules = RecommendationRules(minimumViews = 1000L)
        assertTrue(rules.accepts(card("no-data")))
        assertTrue(rules.accepts(card("enough").copy(view = 1000L)))
        assertFalse(rules.accepts(card("few").copy(view = 999L)))
    }

    @Test
    fun repeatedPlaylistContentDoesNotLoopForever() = runTest {
        val first = card("a")
        var calls = 0
        val continuation = checkNotNull(buildFreshVideoCardPlaylistContinuation(
            seedCards = listOf(first), nextCursor = 2, hasMore = true,
            playlistItemFactory = { PlayerPlaylistItem(it.bvid) },
        ) { cursor ->
            check(++calls <= 3)
            VideoCardPlaylistPage(listOf(first), cursor + 1, true)
        })
        assertTrue(continuation.loadNextPage().items.isEmpty())
        assertFalse(continuation.hasMore)
        assertEquals(3, calls)
    }
}
