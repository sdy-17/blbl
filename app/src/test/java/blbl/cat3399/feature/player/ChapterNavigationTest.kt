package blbl.cat3399.feature.player

import blbl.cat3399.core.api.video.VideoChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterNavigationTest {
    private fun chapters(raw: String, duration: Long = 4_500_000) =
        ChapterNavigation.descriptionChapters(raw, duration)

    @Test fun readsMinutesHoursAndChineseSeparators() {
        val body = "课程目录\r\n【00：00】前言\r\n- 01:12 — 第一讲：演示\r\n[1:02:03] 小结"
        assertEquals(
            listOf(VideoChapter(0, "前言"), VideoChapter(72000, "第一讲：演示"), VideoChapter(3723000, "小结")),
            chapters(body),
        )
    }

    @Test fun avoidsAClockScheduleOrASingleTimestamp() {
        assertTrue(chapters("8:30 签到\n10:00 会议").isEmpty())
        assertTrue(chapters("首播时间 01:10\n00:00 目录\n见 https://example.org").isEmpty())
        assertTrue(chapters("00:00 https://example.org\n00:15 正片").isEmpty())
        assertTrue(chapters("").isEmpty())
    }

    @Test fun skipsInvalidTimesAndStopsBeforeEnd() {
        val source = "00:00 开场\n00:60 错误\n0:60:00 错误\n0:01:61 错误\n01:00 正片\n02:00 片尾"
        assertEquals(listOf(0L, 60_000L), chapters(source, 120_000).map { it.startMs })
        assertTrue(chapters(source, 0L).isEmpty())
    }

    @Test fun rejectsRepeatingOrAmbiguousTimelines() {
        assertTrue(chapters("00:00 A\n01:00 B\n00:00 C").isEmpty())
        assertTrue(chapters("00:00 A\n00:00 B").isEmpty())
        assertTrue(chapters("00:00 A\n02:00 B\n01:30 C").isEmpty())
    }

    @Test fun capsWorkForLargeDescriptions() {
        val body = (0..250).joinToString("\n") { "$it:00 第 $it 节" }
        assertEquals(128, chapters(body, 20_000_000).size)
        assertTrue(chapters("x".repeat(40_000) + "\n00:00 A\n01:00 B").isEmpty())
    }

    @Test fun binaryLookupAgreesWithLastStartedChapter() {
        val items = List(512) { VideoChapter(1_000L * (it + 1), it.toString()) }
        assertEquals(-1, ChapterNavigation.indexAt(emptyList(), 0))
        for (pos in -1L..514_000L step 499) {
            assertEquals(items.indexOfLast { it.startMs <= pos }, ChapterNavigation.indexAt(items, pos))
        }
        assertEquals(511, ChapterNavigation.indexAt(items, 512000))
        assertEquals(0, ChapterNavigation.indexAt(items, 1000))
    }
}
