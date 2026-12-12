package blbl.cat3399.feature.my

import blbl.cat3399.core.model.VideoCard
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WatchPlanTest {
    private fun video(id: Int, seconds: Int) = VideoCard(
        bvid = "BV$id", cid = id.toLong(), title = "视频$id", coverUrl = "", durationSec = seconds,
        ownerName = "作者", ownerFace = null, view = null, danmaku = null, pubDate = null, pubDateText = null,
    )

    @Test
    fun fitsACombinationThatGreedySelectionWouldMiss() {
        val videos = listOf(video(1, 540), video(2, 360), video(3, 240))
        assertEquals(videos.drop(1), fitWatchTime(videos, 1f, 10))
        assertEquals(videos, fitWatchTime(videos, 1f, 0))
    }

    @Test
    fun breaksTiesByOriginalOrderAndNeverRepeatsAVideo() {
        val cards = listOf(video(1, 181), video(2, 181), video(3, 119))
        assertEquals(listOf(cards.first(), cards.last()), fitWatchTime(cards, 1f, 5))
        assertEquals(listOf(cards.first()), fitWatchTime(cards.take(1), 1f, 10))
    }

    @Test
    fun accountsForSpeedAndProgressWithoutAddingCompletedOrUnknownVideos() {
        val card = video(1, 1200).copy(progressSec = 300)
        val candidates = listOf(video(2, 0), video(3, 100).copy(progressFinished = true), card)
        assertEquals(emptyList<VideoCard>(), fitWatchTime(candidates, 1f, 10))
        assertEquals(listOf(card), fitWatchTime(candidates, 1.5f, 10))
    }

    @Test
    fun onlySubtractsProgressThatWillActuallyResume() {
        val almostDone = video(1, 3600).copy(progressSec = 3300L)
        assertEquals(300L, almostDone.remainingSeconds(1f))
        assertEquals(3600L, almostDone.remainingSeconds(1f, allowResume = false))
        assertTrue(fitWatchTime(listOf(almostDone), 1f, 10, allowResume = false).isEmpty())
        assertFalse(WatchFilter.SHORT.accepts(almostDone, 1f, allowResume = false))
        assertEquals(3600L, almostDone.copy(progressSec = 3590L).remainingSeconds(1f))
        assertEquals(3600L, almostDone.copy(progressSec = 4L).remainingSeconds(1f))
    }

    @Test
    fun matchesBruteForceOnShortLists() {
        val random = Random(90)
        repeat(80) {
            val items = List(8) { video(it, random.nextInt(1, 600)) }
            val best = (0 until (1 shl items.size)).maxOf { mask ->
                items.indices.sumOf { if ((1 shl it) and mask != 0) items[it].durationSec else 0 }
                    .takeIf { it <= 600 } ?: 0
            }
            val plan = fitWatchTime(items, 1f, 10)
            assertEquals(best, plan.sumOf { it.durationSec })
            assertEquals(plan, items.filter { it in plan })
        }
    }
}
