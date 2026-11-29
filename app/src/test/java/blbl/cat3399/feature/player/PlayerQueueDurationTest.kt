package blbl.cat3399.feature.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerQueueDurationTest {
    @Test
    fun middleEpisodeUsesPlayerDurationAndOnlyCountsItsUnplayedPortion() {
        val queue = PlayerQueueDuration(listOf(600, 800, 1200), index = 1)
        assertEquals(QueueTimeEstimate(2600, 1500, false, false, 1f), queue.estimate(900_000, 600_000, 1f, false))
        assertEquals(QueueTimeEstimate(2600, 750, false, false, 2f), queue.estimate(900_000, 600_000, 2f, false))
    }

    @Test
    fun switchingEpisodesKeepsTheCatalogTotalWhileUsingTheActiveStreamForRemainingTime() {
        val episodes = listOf(452, 440, 448, 498, 427, 435, 461, 438, 489, 457, 512, 684)
        val first = PlayerQueueDuration(episodes, 0).estimate(451_583, 0, 1f, false)
        val second = PlayerQueueDuration(episodes, 1).estimate(441_000, 10_000, 1f, false)
        assertEquals(5741L, first.totalSec)
        assertEquals(first.totalSec, second.totalSec)
        assertEquals(5280L, second.remainingSec)
    }

    @Test
    fun lastEpisodeUsesListedDurationAndClampsSeekPastEnd() {
        val queue = PlayerQueueDuration(listOf(900, 1200), index = 1)
        assertEquals(QueueTimeEstimate(2100, 0, false, false, 1f), queue.estimate(-1, 1_205_000, 1f, false))
    }

    @Test
    fun unknownEarlierDurationDoesNotMakeRemainingTimeUnknown() {
        val queue = PlayerQueueDuration(listOf(0, 300), index = 1)
        assertEquals(QueueTimeEstimate(300, 300, true, false, 1f), queue.estimate(0, 0, 1f, false))
    }

    @Test
    fun unknownFutureEpisodesOrMorePagesOnlyGiveALowerBound() {
        val partial = QueueTimeEstimate(300, 299, true, true, 1f)
        assertEquals(partial, PlayerQueueDuration(listOf(300, 0), 0).estimate(0, 1000, 1f, false))
        assertEquals(partial, PlayerQueueDuration(listOf(300), 0).estimate(0, 1000, 1f, true))
    }

    @Test
    fun missingCurrentDurationUsesLaterEpisodesUntilPlaybackReportsIt() {
        val queue = PlayerQueueDuration(listOf(0, 600), index = 0)
        assertEquals(QueueTimeEstimate(630, 600, true, true, 1f), queue.estimate(0, 30_000, 1f, false))
        assertEquals(QueueTimeEstimate(900, 870, false, false, 1f), queue.estimate(300_000, 30_000, 1f, false))
    }
}
