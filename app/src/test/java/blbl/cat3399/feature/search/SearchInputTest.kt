package blbl.cat3399.feature.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchInputTest {
    @Test
    fun openingMediaOrEditingDraftDoesNotReplaceSearchBehindCurrentPages() {
        val state = SearchState()
        assertEquals(SearchInput.Keyword("猫咪"), state.submit("  猫咪  "))
        state.query = "尚未提交的内容"
        val link = "【分享】 https://www.bilibili.com/video/BV1xx411c7mD?p=2&token=private"
        assertTrue(SearchInput.suppressSuggestions(link))
        assertTrue(state.submit(link) is SearchInput.Media)
        assertEquals("猫咪", state.committedQuery)
        assertTrue(state.submit("BV1xx411c7mD") is SearchInput.Media)
        assertEquals("猫咪", state.committedQuery)
        state.submit("狗狗")
        assertEquals("狗狗", state.committedQuery)
    }

    @Test
    fun unsupportedLinksAreNeitherSearchTermsNorSuggestions() {
        val state = SearchState()
        state.submit("旧查询")
        for (input in listOf(
            "https://www.bilibili.com/video/BV11?token=private",
            "分享 https://example.org/?target=abc",
            "space.bilibili.com/0?share=abc",
            "example.org/link?q=secret",
            "//example.org/link",
            "b23.tv/a%2Fb",
        )) {
            assertTrue(SearchInput.suppressSuggestions(input))
            assertEquals(SearchInput.UnsupportedLink, state.submit(input))
            assertEquals("旧查询", state.committedQuery)
        }
        for (input in listOf("4:3 画幅", "BV短", "Java 17", "3.5 / 5")) {
            assertFalse(SearchInput.suppressSuggestions(input))
            assertEquals(SearchInput.Keyword(input), state.submit(input))
        }
    }

    @Test
    fun recognitionWaitsForResumeAndIsConsumedOnlyOnce() {
        val voice = VoiceSearchInput()
        voice.begin("mid:1")
        voice.receive("  BV1xx411c7mD  ")
        assertNull(voice.take("mid:1", resumed = false, hidden = false))
        assertEquals("BV1xx411c7mD", voice.take("mid:1", resumed = true, hidden = false))
        assertNull(voice.take("mid:1", resumed = true, hidden = false))
    }

    @Test
    fun cancelledHiddenAndOtherProfileResultsAreDiscarded() {
        val voice = VoiceSearchInput()
        voice.begin("mid:1")
        voice.receive("未提交")
        assertNull(voice.take("mid:2", resumed = false, hidden = false))
        assertNull(voice.take("mid:1", resumed = true, hidden = false))
        voice.begin("guest")
        voice.receive("未提交")
        assertNull(voice.take("guest", resumed = true, hidden = true))
        assertNull(voice.take("guest", resumed = true, hidden = false))
        voice.begin("guest")
        voice.cancel()
        voice.receive("过期结果")
        assertNull(voice.take("guest", resumed = true, hidden = false))
    }
}
