package blbl.cat3399.feature.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedMediaTest {
    @Test
    fun handlesRawBvAndSharedTextWithPartAndTimestamp() {
        assertEquals(SharedMedia.Video("BV1xx411c7mD", null, null), SharedMedia.parse("  bv1xx411c7mD "))
        assertEquals(SharedMedia.Video("BV1xx411c7mD", 2, 75),
            SharedMedia.parse("【视频】 https://www.bilibili.com/video/BV1xx411c7mD/?p=2&t=75。"))
        assertEquals(SharedMedia.Video("BV1xx411c7mD", null, null),
            SharedMedia.parse("m.bilibili.com/video/BV1xx411c7mD?p=0&t=-1"))
    }

    @Test
    fun acceptsAvIdsWithAndWithoutPartParameters() {
        assertEquals(SharedMedia.Video("", null, null, 170001), SharedMedia.parse("av170001"))
        assertEquals(SharedMedia.Video("", 3, 10, 170001),
            SharedMedia.parse("https://www.bilibili.com/video/av170001?p=3&t=10"))
        assertNull(SharedMedia.parse("av0"))
    }

    @Test
    fun extractsOnlyExpectedIds() {
        assertEquals(SharedMedia.Author(32), SharedMedia.parse("space.bilibili.com/32/video"))
        assertEquals(SharedMedia.Live(90), SharedMedia.parse("https://live.bilibili.com/90?foo=bar"))
        assertEquals(SharedMedia.Season(8, false), SharedMedia.parse("www.bilibili.com/bangumi/play/ss8"))
        assertEquals(SharedMedia.Season(9, true), SharedMedia.parse("www.bilibili.com/bangumi/play/ep9"))
        assertEquals(SharedMedia.ShortLink("abc-1"), SharedMedia.parse("分享 https://b23.tv/abc-1?share=1"))
    }

    @Test
    fun ordinaryQueriesAndInvalidOrImpersonatedLinksAreNotOpened() {
        listOf("普通 搜索", "BV短", "https://b23.tv.example.com/abc", "https://u:p@b23.tv/abc",
            "https://b23.tv/a%2Fb", "https://space.bilibili.com/0", "https://live.bilibili.com/-1",
            "https://www.bilibili.com/bangumi/play/av99", "https://www.bilibili.com/video/BV11")
            .forEach { assertNull(it, SharedMedia.parse(it)) }
    }
}
