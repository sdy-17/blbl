package blbl.cat3399.feature.player.danmaku

import blbl.cat3399.core.model.Danmaku
import org.junit.Assert.assertEquals
import org.junit.Test

class RepeatedDanmakuTest {
    private val first = Danmaku(1000, 1, "来了", 0x0000FF, 25, 1, dmid = 11L, attr = 4)

    @Test fun mergesInterleavedMessagesAndPreservesFirstStyleAndOrder() {
        val other = first.copy(timeMs = 1300, text = "好")
        val differentMode = first.copy(timeMs = 2000, mode = 4)
        val afterWindow = first.copy(timeMs = 4001)
        val result = mergeRepeatedDanmaku(
            listOf(first, other, differentMode, first.copy(timeMs = 2400, text = " 来了 "), first.copy(timeMs = 4000), afterWindow),
        )
        assertEquals(listOf(first.copy(text = "来了 ×3"), other, differentMode, afterWindow), result)
    }

    @Test fun specialModesAndEmptyTextAreLeftAlone() {
        val special = first.copy(mode = 7)
        val blank = first.copy(text = " ")
        val list = listOf(special, special, blank, blank)
        assertEquals(list, mergeRepeatedDanmaku(list))
    }
}
