package blbl.cat3399.feature.player

import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.feature.player.danmaku.DanmakuLocalRules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DanmakuTranscriptTest {
    private fun row(time: Int, text: String, liked: Boolean = false) =
        Danmaku(time, 1, text, 0, 24, 1, midHash = "private", dmid = 123, attr = if (liked) 4 else 1)

    @Test
    fun respectsLocalShieldDurationAndStableOrderAtOverlappingSegmentBoundaries() = runBlocking {
        val rows = DanmakuTranscript.read(
            listOf(
                listOf(row(3, "赞A", true), row(5, " 禁言 "), row(8, "HidDEN", true)),
                listOf(row(-1, "负数"), row(0, "  开场 "), row(3, "赞B"), row(9, "  "), row(10, "结束")),
            ),
            DanmakuLocalRules(keywords = listOf("禁言", "hidden"), maxVisible = 1), 10L,
        )
        assertEquals(3, rows.size)
        val all = rows.search("", false)
        assertEquals(listOf("开场", "赞A", "赞B"), all.map { it.text })
        assertEquals(listOf(0L, 3L, 3L), all.map { it.startMs })
        assertEquals(0, all.subtitleIndexAt(0))
        assertEquals(listOf("赞A"), rows.search(" 赞 ", true).map { it.text })
        assertTrue(rows.search("private", false).isEmpty())
    }

    @Test
    fun switchingFiltersKeepsOriginalTextAndTimestampsEvenWithUnknownDuration() = runBlocking {
        val rows = DanmakuTranscript.read(
            listOf(listOf(row(912, "ABC📌"), row(1928, "Test"), row(2016, "aBc", true))),
            DanmakuLocalRules(), null,
        )
        assertEquals(listOf("ABC📌", "aBc"), rows.search("abC", false).map { it.text })
        assertEquals(2016L, rows.search("ABC", true).single().startMs)
        assertEquals("aBc", rows.search("", true).single().text)
        assertTrue(rows.search("Test", true).isEmpty())
        assertEquals(3, rows.search("  ", false).size)
    }

    @Test
    fun emptyAndOversizedRowsCannotAppearEvenAmongPopularMessages() = runBlocking {
        for (segments in listOf(emptyList(), listOf(listOf(row(0, "x".repeat(2049), true))))) {
            val rows = DanmakuTranscript.read(segments, DanmakuLocalRules(), -1L)
            assertEquals(0, rows.size)
            assertTrue(rows.search("", true).isEmpty())
        }
    }

    @Test
    fun matchingIncludesDistantSegmentsWithoutBuildingCuesForEveryRow() = runBlocking {
        val segments = (0 until 20).map { n ->
            List(1200) { i -> row(n * 360000 + i * 100, if (i == 0) "片段$n" else "消息") }
        }
        val rows = DanmakuTranscript.read(segments, DanmakuLocalRules(), null)
        assertEquals(24000, rows.size)
        assertEquals(20, rows.search("片段", false).size)
        assertEquals(19 * 360000L, rows.search("片段19", false).single().startMs)
    }
}
