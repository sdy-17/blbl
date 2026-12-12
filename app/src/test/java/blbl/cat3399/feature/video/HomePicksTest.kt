package blbl.cat3399.feature.video

import blbl.cat3399.core.model.VideoCard
import org.junit.Assert.*
import org.junit.Test

class HomePicksTest {
    private fun video(id: Int, seconds: Int = 10) = VideoCard(
        bvid = "BV$id", cid = id.toLong(), title = "video $id", coverUrl = "",
        ownerName = "", ownerFace = null, durationSec = seconds, view = null, danmaku = null,
        pubDate = null, pubDateText = null,
    )

    @Test fun durationsPartitionKnownLengthsAndKeepUnknownOnlyInAll() {
        val first = listOf(1, 300, 1200, 3600)
        val last = listOf(299, 1199, 3599, Int.MAX_VALUE)
        for ((index, filter) in FeedDuration.entries.drop(1).withIndex()) {
            for (length in listOf(first[index], last[index])) {
                assertEquals(listOf(FeedDuration.ANY, filter), FeedDuration.entries.filter { it.includes(length) })
            }
        }
        assertEquals(listOf(FeedDuration.ANY), FeedDuration.entries.filter { it.includes(0) })
    }

    @Test fun selectionFollowsTapOrderAcrossRebindAndRetainsPlaybackSnapshot() {
        val picks = HomePicks()
        picks.attach("alice")
        val a = video(1)
        val b = video(2)
        val c = video(3)
        listOf(b, a, c).forEach { assertEquals(PickChange.ADDED, picks.toggle(it)) }
        val playing = picks.snapshot()
        assertEquals(PickChange.REMOVED, picks.toggle(a.copy(title = "updated")))
        assertEquals(2, picks.number(c))
        picks.toggle(a)
        assertEquals(listOf(b, c, a), picks.snapshot())
        picks.clear()
        assertEquals(listOf(b, a, c), playing)
        assertNull(picks.number(c))
    }

    @Test fun changingAccountClearsPicksAndViewOptions() {
        val picks = HomePicks()
        picks.attach("a")
        picks.duration = FeedDuration.MEDIUM
        picks.editing = true
        picks.toggle(video(1, 0))
        assertTrue(picks.hasUnknownDuration)
        assertFalse(picks.attach("a"))
        assertEquals(1, picks.size)
        assertTrue(picks.attach("b"))
        assertEquals(0, picks.size)
        assertFalse(picks.editing)
        assertEquals(FeedDuration.ANY, picks.duration)
    }

    @Test fun recyclingTabsKeepsSeparateSelectionsAndCannotChangeOwnerByCheckingIt() {
        val model = HomePicksViewModel()
        val first = model.forPage("recommend")
        first.attach("alice")
        first.toggle(video(5))
        assertFalse(first.matches("bob"))
        assertTrue(first.matches("alice"))
        assertEquals(0, model.forPage("popular").size)
        assertEquals(listOf(video(5)), model.forPage("recommend").snapshot())
    }

    @Test fun fullQueueAllowsRemovalAndRejectsInvalidTargets() {
        val picks = HomePicks()
        assertEquals(PickChange.UNPLAYABLE, picks.toggle(video(3).copy(bvid = "", aid = null)))
        repeat(HomePicks.LIMIT) { picks.toggle(video(it, Int.MAX_VALUE)) }
        assertEquals(HomePicks.LIMIT * Int.MAX_VALUE.toLong(), picks.seconds)
        assertEquals(PickChange.FULL, picks.toggle(video(222)))
        assertEquals(PickChange.REMOVED, picks.toggle(video(0)))
        assertEquals(PickChange.ADDED, picks.toggle(video(222)))
    }

    @Test fun movingBothWaysUpdatesNumbersAndLookupWithoutChangingActivePlayback() {
        val picks = HomePicks()
        val cards = (1..4).map { video(it, it * 60) }
        cards.forEach { picks.toggle(it) }
        val playing = picks.snapshot()
        assertTrue(picks.move(cards.last().stableKey(), 0))
        assertTrue(picks.move(cards.first().stableKey(), 3))
        assertEquals(listOf(cards[3], cards[1], cards[2], cards[0]), picks.snapshot())
        assertEquals(cards, playing)
        assertEquals(600L, picks.seconds)
        picks.snapshot().forEachIndexed { index, card ->
            assertEquals(index + 1, picks.number(card))
            val playbackIndex = picks.indexOf(card.copy(title = "new title").stableKey())
            assertEquals(card, picks.snapshot()[playbackIndex])
        }
    }

    @Test fun invalidMovesAndStaleKeysNeverSelectAnotherCard() {
        val picks = HomePicks()
        picks.attach("alice")
        val one = video(1)
        val two = video(2)
        picks.toggle(one)
        picks.toggle(two)
        assertFalse(picks.move(one.stableKey(), -1))
        assertFalse(picks.move(one.stableKey(), 2))
        assertFalse(picks.move(two.stableKey(), 1))
        assertTrue(picks.remove(one.stableKey()))
        assertFalse(picks.remove(one.stableKey()))
        assertFalse(picks.move(one.stableKey(), 0))
        assertEquals(-1, picks.indexOf(one.stableKey()))
        assertEquals(listOf(two), picks.snapshot())
        assertEquals(1, picks.number(two))
        picks.attach("bob")
        picks.toggle(one)
        assertEquals(-1, picks.indexOf(two.stableKey()))
        assertFalse(picks.move(two.stableKey(), 0))
        assertEquals(listOf(one), picks.snapshot())
    }

    @Test fun recommendationPruningRetainsCustomOrderAndUpdatesDuration() {
        val picks = HomePicks()
        val cards = listOf(video(1, 0), video(2, 500), video(3, 10), video(4, 900))
        cards.forEach { picks.toggle(it) }
        assertTrue(picks.move(cards[3].stableKey(), 0))
        assertTrue(picks.hasUnknownDuration)
        assertTrue(picks.retain { it.durationSec >= 300 })
        assertFalse(picks.retain { it.durationSec >= 300 })
        assertEquals(listOf(cards[3], cards[1]), picks.snapshot())
        assertFalse(picks.hasUnknownDuration)
        assertEquals(1400L, picks.seconds)
        assertNull(picks.number(cards[2]))
        assertEquals(2, picks.number(cards[1]))
        assertTrue(picks.retain { false })
        assertEquals(0, picks.size)
        assertEquals(-1, picks.indexOf(cards[3].stableKey()))
    }

    @Test fun movingLastToFirstAtCapacityAllowsRemovingAndAppendingTheSameCard() {
        val picks = HomePicks()
        repeat(HomePicks.LIMIT) { picks.toggle(video(it)) }
        val last = video(HomePicks.LIMIT - 1)
        assertTrue(picks.move(last.stableKey(), 0))
        assertEquals(1, picks.number(last))
        assertEquals(PickChange.REMOVED, picks.toggle(last))
        assertEquals(PickChange.ADDED, picks.toggle(last))
        assertEquals(HomePicks.LIMIT, picks.number(last))
        assertEquals((0 until HomePicks.LIMIT).map { video(it) }, picks.snapshot())
    }

    @Test fun emptyFilteredPageCanContinueBeforeOfferingToClear() {
        assertEquals(GridAction.MORE, GridAction.afterPage(0, 0, false, true))
        assertEquals(GridAction.CLEAR_DURATION, GridAction.afterPage(0, 0, true, true))
        assertEquals(GridAction.REFRESH, GridAction.afterPage(0, 0, true, false))
        assertEquals(GridAction.NONE, GridAction.afterPage(4, 0, true, true))
        assertEquals(GridAction.NONE, GridAction.afterPage(4, 4, false, false))
    }
}
