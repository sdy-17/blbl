package blbl.cat3399.feature.player.danmaku

import org.junit.Assert.*
import org.junit.Test

class DanmakuLocalRulesTest {
    @Test
    fun keywordsAreLiteralCaseInsensitiveAndExcludedFromDebugOutput() {
        val words = requireNotNull(DanmakuLocalRules.parseKeywords(" 剧透，Spoiler, spoiler；a.b、two words\n\n剧透 "))
        assertEquals(listOf("剧透", "Spoiler", "a.b", "two words"), words)
        val rules = DanmakuLocalRules(keywords = words)
        assertTrue(rules.blocks("请勿剧透"))
        assertTrue(rules.blocks("NO SPOILERS"))
        assertTrue(rules.blocks("A.B"))
        assertFalse(rules.blocks("a+b"))
        assertFalse(rules.toString().contains("剧透"))
        assertFalse(DanmakuLocalRules().blocks("剧透"))
    }

    @Test
    fun editingCanAddReplaceOrRemoveWithoutTruncatingExistingWords() {
        val rules = DanmakuLocalRules(keywords = listOf("one", "two"))
        assertEquals(listOf("one", "two", "three"), rules.editKeywords(null, "TWO,three"))
        assertEquals(listOf("three", "four", "two"), rules.editKeywords(0, "three;four"))
        assertEquals(listOf("one"), rules.editKeywords(1, ""))
        assertNull(rules.editKeywords(5, "invalid"))
        assertNull(rules.editKeywords(0, "x".repeat(DanmakuLocalRules.MAX_KEYWORD_LENGTH + 1)))
        assertNull(rules.editKeywords(null, (1..DanmakuLocalRules.MAX_KEYWORDS).joinToString(",")))
        assertEquals(listOf("one", "two"), rules.keywords)
    }

    @Test
    fun switchingDisplaySettingsPreservesKeywordsAndNormalizesInvalidPreferences() {
        val original = DanmakuLocalRules(keywords = listOf("spoiler"))
        val active = original.withDisplaySettings(10, "auto")
        assertEquals(DanmakuSubtitleProtection.AUTO, active.subtitleProtection)
        assertTrue(active.blocks("Spoiler"))
        assertFalse(active.full(9))
        assertTrue(active.full(10))
        assertTrue(active.full(11))
        assertFalse(original.full(Int.MAX_VALUE))
        assertEquals(original, active.withDisplaySettings(-1, "invalid"))
    }

    @Test
    fun seekChoosesLatestVisibleMessagesInOrderWithoutCountingBlockedOrFutureOnes() {
        val messages = listOf("before", "1", "2", "3", "4", "5", "6", "hide", " ", "7", "future")
        val rules = DanmakuLocalRules(keywords = listOf("HIDE"), maxVisible = 5)
        val start = rules.rebuildStart(1, 10, messages::get)
        assertEquals(3, start)
        assertEquals(listOf("3", "4", "5", "6", "7"),
            messages.subList(start, 10).filter { it.isNotBlank() && !rules.blocks(it) })
        assertEquals(1, rules.copy(maxVisible = 0).rebuildStart(1, 10, messages::get))
        assertEquals(8, rules.rebuildStart(1, 8) { "hide" })
    }

    @Test
    fun subtitleAvoidanceTracksSubtitleSizePaddingAndCurrentArea() {
        fun height(mode: DanmakuSubtitleProtection, size: Float = 50f, padding: Float = .15f, area: Float = 1f) =
            danmakuUsableHeight(1000, 10, 50, area, mode, size, padding)
        val auto = DanmakuSubtitleProtection.AUTO
        assertEquals(940, height(DanmakuSubtitleProtection.OFF))
        assertEquals(940, height(auto, size = 0f))
        assertEquals(700, height(auto))
        assertEquals(770, height(auto, size = 25f))
        assertEquals(550, height(auto, padding = .30f))
        assertEquals(470, height(auto, area = .5f))
        assertEquals(740, height(DanmakuSubtitleProtection.ALWAYS, size = 0f))
        assertEquals(700, height(DanmakuSubtitleProtection.ALWAYS))
        assertEquals(0, danmakuUsableHeight(100, 4, 10, 1f, auto, 60f, .3f))
    }
}
