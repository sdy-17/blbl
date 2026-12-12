package blbl.cat3399.feature.player.danmaku

import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.feature.player.danmaku.model.DanmakuCacheState
import blbl.cat3399.feature.player.danmaku.model.DanmakuItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuLifecycleTest {
    @Test fun plainTextAndUnfinishedMarkersNeedNoEmotePanel() {
        assertFalse(mayContainEmote(""))
        assertFalse(mayContainEmote("普通弹幕"))
        assertFalse(mayContainEmote("这是 [尚未结束"))
        assertFalse(mayContainEmote("[]"))
        assertFalse(mayContainEmote("]["))
        assertTrue(mayContainEmote("这就来 [doge]"))
        assertTrue(mayContainEmote("[] [猫]"))
    }

    private val scroll = Danmaku(5_000, 1, "滚动", 0xFFFFFF, 25, 1)

    @Test fun seekRestoresOriginalStartAndExpiresEachModeAtItsOwnDeadline() {
        fun start(item: Danmaku, rollingMs: Int = 6_000) = item.startAtSeek(10_000, rollingMs, 4_000)
        assertEquals(5_000, start(scroll))
        assertEquals(-1, start(scroll.copy(timeMs = 4_000)))
        assertEquals(-1, start(scroll.copy(timeMs = 10_001)))
        assertEquals(10_000, start(scroll.copy(timeMs = 10_000)))
        for (mode in listOf(4, 5)) {
            val fixed = scroll.copy(mode = mode)
            assertEquals(-1, start(fixed))
            assertEquals(-1, start(fixed.copy(timeMs = 6_000)))
            assertEquals(6_001, start(fixed.copy(timeMs = 6_001), rollingMs = 2_500))
        }
        assertEquals(-1, start(scroll.copy(timeMs = 7_500), rollingMs = 2_500))
    }

    @Test fun expiredAndBlockedItemsDoNotDisplaceEarlierVisibleScrollOnSeek() {
        val comments = listOf(
            scroll,
            scroll.copy(timeMs = 5_500, mode = 5),
            scroll.copy(timeMs = 7_000, text = "屏蔽"),
            scroll.copy(timeMs = 8_000, mode = 4),
        )
        val rules = DanmakuLocalRules(keywords = listOf("屏蔽"), maxVisible = 2)
        val first = rules.rebuildStart(0, comments.size) {
            val data = comments[it]
            if (data.startAtSeek(10_000, 6_000, 4_000) < 0) null else data.text
        }
        assertEquals(0, first)
    }

    @Test fun staleCacheCompletionCannotReplaceNewWorkEvenWhenStyleDidNotChange() {
        val item = DanmakuItem(scroll)
        val first = item.beginCacheBuild()
        assertTrue(item.isBuildingCache(first))
        assertNull(item.releaseCache())
        assertFalse(item.isBuildingCache(first))
        val second = item.beginCacheBuild()
        assertFalse(item.finishCacheBuild(first, 7, null))
        assertTrue(item.isBuildingCache(second))
        assertEquals(DanmakuCacheState.Rendering, item.cacheState)
        assertTrue(item.finishCacheBuild(second, 7, null))
        assertEquals(DanmakuCacheState.Error, item.cacheState)
        assertFalse(item.finishCacheBuild(second, 7, null))
        item.releaseCache()
        assertEquals(DanmakuCacheState.Init, item.cacheState)
        assertEquals(-1, item.cacheGeneration)
    }

    @Test fun oversizedCommentsUseDirectDrawingWithoutOverflowingPixelLimit() {
        assertTrue(canCacheDanmaku(640, 48))
        assertTrue(canCacheDanmaku(4_096, 128))
        assertFalse(canCacheDanmaku(4_097, 1))
        assertFalse(canCacheDanmaku(4_096, 129))
        assertFalse(canCacheDanmaku(Int.MAX_VALUE, Int.MAX_VALUE))
        assertFalse(canCacheDanmaku(0, 24))
    }
}
