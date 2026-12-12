package blbl.cat3399.feature.my

import blbl.cat3399.core.model.FavFolder
import blbl.cat3399.core.model.HistoryEntry
import blbl.cat3399.core.model.LiveRoomCard
import blbl.cat3399.core.model.VideoCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryLibraryTest {
    private val card = VideoCard(
        bvid = "BVabc123", cid = 11L, aid = 101L, title = "夜间摄影", coverUrl = "", durationSec = 120,
        ownerName = "Studio 林", ownerFace = null, ownerMid = 49L,
        view = null, danmaku = null, pubDate = null, pubDateText = null, progressSec = 12L,
    )
    private val video = HistoryEntry.Video(card)
    private val room = HistoryEntry.Live(
        LiveRoomCard(
            roomId = 512L, uid = 21L, title = "城市夜景", uname = "海风", coverUrl = "", faceUrl = null,
            online = 89L, isLive = true, parentAreaId = null, parentAreaName = "生活",
            areaId = null, areaName = "户外", keyframe = null,
        ),
    )

    @Test
    fun matchesMultipleFieldsWithoutMixingVideoAndLiveIdentities() {
        assertTrue(HistoryFilter("  摄影　@studio  UID:49 ").accepts(video))
        assertTrue(HistoryFilter("AV101 bvABC").accepts(video))
        assertFalse(HistoryFilter("@摄影").accepts(video))
        assertFalse(HistoryFilter("夜景 uid49").accepts(room))
        assertTrue(HistoryFilter("海风 512 生活 户外 UID：21").accepts(room))
        assertFalse(HistoryFilter("夜间 海风").accepts(room))
        assertFalse(HistoryFilter("　 ").active)
    }

    @Test
    fun progressFiltersAreMutuallyExclusive() {
        val complete = HistoryEntry.Video(card.copy(progressFinished = true))
        val unfinished = HistoryFilter(progress = HistoryProgress.UNFINISHED)
        assertTrue(unfinished.accepts(video))
        assertFalse(unfinished.accepts(complete))
        assertFalse(unfinished.accepts(room))
        assertTrue(HistoryFilter(progress = HistoryProgress.FINISHED).accepts(complete))
        val live = HistoryFilter(progress = HistoryProgress.ON_AIR)
        assertTrue(live.accepts(room))
        assertFalse(live.accepts(room.copy(card = room.card.copy(isLive = false))))
        assertFalse(live.accepts(video))
    }

    @Test
    fun clearingSearchRestoresScannedPagesInOrderWithoutDeletedEntries() {
        val library = HistoryLibrary()
        val query = HistoryFilter("海风")
        assertTrue(library.append(listOf(video, video), query).isEmpty())
        assertEquals(listOf(room), library.append(listOf(video, room), query))
        assertEquals(2, library.size)
        assertEquals(listOf(video, room), library.visible(HistoryFilter()))
        library.remove(video.stableKey())
        assertTrue(library.append(listOf(video), HistoryFilter()).isEmpty())
        assertEquals(listOf(room), library.visible(HistoryFilter()))
        library.clear()
        assertEquals(listOf(video), library.append(listOf(video), HistoryFilter()))
    }

    @Test
    fun progressRefreshUpdatesHiddenEntriesAndKeepsLatestPart() {
        val library = HistoryLibrary()
        val finished = HistoryFilter(progress = HistoryProgress.FINISHED)
        assertTrue(library.append(listOf(room, video), finished).isEmpty())
        val updated = video.copy(card = card.copy(cid = 22L, progressFinished = true))
        assertTrue(library.refresh(listOf(updated, video)))
        assertEquals(listOf(updated), library.visible(finished))
        assertEquals(listOf(room, updated), library.visible(HistoryFilter()))
        assertFalse(library.refresh(listOf(updated)))
    }

    @Test
    fun progressNeedsAValidPartAndDoesNotOverflowOrResumeNearTheEnd() {
        assertEquals(12_000L, card.historyPositionMs())
        assertNull(card.copy(cid = null).historyPositionMs())
        assertNull(card.copy(progressSec = Long.MAX_VALUE).historyPositionMs())
        assertNull(card.copy(progressSec = 110L).historyPositionMs())
        assertNull(card.copy(progressFinished = true).historyPositionMs())
        assertEquals(120L, card.copy(cid = null).remainingSeconds(1f))
        assertTrue(continueWatching(listOf(card.copy(cid = null), card), 1f).isEmpty())
    }

    @Test
    fun folderSearchPreservesTheOriginalOrderAndIds() {
        val first = FavFolder(3L, "AI 课程", null, 4)
        val other = FavFolder(2L, "摄影", null, 1)
        val last = FavFolder(1L, "课程 · AI", null, 2)
        val folders = listOf(first, other, last)
        assertEquals(listOf(first, last), folders.matchingFolders("课程　ai"))
        assertEquals(folders, folders.matchingFolders(" "))
    }
}
