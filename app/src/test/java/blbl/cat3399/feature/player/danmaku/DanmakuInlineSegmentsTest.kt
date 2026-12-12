package blbl.cat3399.feature.player.danmaku

import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.feature.player.danmaku.model.DanmakuInlineSegment.Emote
import blbl.cat3399.feature.player.danmaku.model.DanmakuInlineSegment.HighLikeIcon
import blbl.cat3399.feature.player.danmaku.model.DanmakuInlineSegment.Text
import blbl.cat3399.feature.player.danmaku.model.DanmakuItem
import blbl.cat3399.feature.player.danmaku.model.parseDanmakuSegments
import org.junit.Assert.*
import org.junit.Test

class DanmakuInlineSegmentsTest {
    @Test
    fun plainAndUnknownTokensUseTheDirectTextPath() {
        assertNull(parseDanmakuSegments("普通文字", false) { error("unexpected lookup") })
        assertNull(parseDanmakuSegments("[未识别] [不完整", false) { null })
        assertNull(parseDanmakuSegments("[a]", false) { "invalid" })
    }

    @Test
    fun preservesLiteralRangesAndAdjacentImages() {
        val url = "https://example.test/icon"
        val result = parseDanmakuSegments("A[?][a][a]B[", true) { if (it == "[a]") url else null }
        assertEquals(listOf(HighLikeIcon, Text(0, 4), Emote(url), Emote(url), Text(10, 12)), result)
    }

    @Test
    fun changingHighLikeVisibilityDoesNotReuseAnIncompatibleCachedLayout() {
        val item = DanmakuItem(Danmaku(0, 1, "文字", 0, 18, 0, attr = 4))
        val shown = item.inlineSegments(true)
        assertEquals(listOf(HighLikeIcon, Text(0, 2)), shown)
        assertSame(shown, item.inlineSegments(true))
        assertNull(item.inlineSegments(false))
        assertEquals(shown, item.inlineSegments(true))
    }
}
