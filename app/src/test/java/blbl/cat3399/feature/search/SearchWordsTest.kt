package blbl.cat3399.feature.search

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchWordsTest {
    @Test fun removingCharactersReusesOnlyTheMatchingFreshPrefix() = runTest {
        var now = 100L
        val words = SearchWords(now = { now })
        var calls = 0
        fun query(term: String, force: Boolean = false) =
            words.load(this, term, force, {}) { key -> calls++; listOf("$key-$calls") }
        query("A")
        advanceUntilIdle()
        query("AB")
        advanceUntilIdle()
        query("a")
        assertEquals("A-1", words.rows().single().keyword)
        assertEquals(2, calls)
        now += 90_000L
        assertTrue(words.expired())
        query("a")
        advanceUntilIdle()
        assertEquals("a-3", words.rows().single().keyword)
        query("a", force = true)
        advanceUntilIdle()
        assertEquals("a-4", words.rows().single().keyword)
    }

    @Test fun switchingProfileOrRecordModeForgetsOldResponsesAndCancelsPendingWork() = runTest {
        val words = SearchWords()
        var calls = 0
        fun query(term: String) = words.load(this, term, render = {}) { calls++; listOf("$it-$calls") }
        query("A")
        advanceUntilIdle()
        query("AB")
        words.reset(privateViewing = true)
        advanceUntilIdle()
        assertEquals(1, calls)
        assertTrue(words.rows().isEmpty())
        for (key in listOf("A", "AB", "A")) {
            query(key)
            advanceUntilIdle()
        }
        assertEquals(4, calls)
        words.reset(privateViewing = false)
        assertTrue(words.rows().isEmpty())
        query("A")
        advanceUntilIdle()
        assertEquals("A-5", words.rows().single().keyword)
    }

    @Test fun boundedCacheAndValidEmptyRefreshDoNotBringBackDeletedRows() = runTest {
        val words = SearchWords()
        var calls = 0
        for (key in listOf("a", "b", "c", "d", "e", "f", "g", "a")) {
            words.load(this, key, render = {}) { calls++; listOf(it) }
            advanceUntilIdle()
        }
        assertEquals(8, calls)
        words.load(this, "a", force = true, render = {}) { emptyList() }
        advanceUntilIdle()
        assertEquals(WordStatus.EMPTY, words.rows().single().status)
    }

    @Test fun hotListKeepsItsOwnRanksDuringFailedRefreshAndRevalidatesAfterTenMinutes() = runTest {
        var now = 500L
        val hot = SearchWords(hot = true, now = { now })
        hot.load(this, "", render = {}) { listOf("甲", "乙", "甲", "丙") }
        advanceUntilIdle()
        assertEquals(listOf(1,2,3), hot.rows().map { it.rank })
        now += 599_999
        assertFalse(hot.expired())
        now++
        assertTrue(hot.expired())
        hot.load(this, "", render = {}) { throw IOException("offline") }
        advanceUntilIdle()
        assertEquals(listOf(0,1,2,3), hot.rows().map { it.rank })
        assertTrue(hot.rows().first().canRetry)
        hot.load(this, "", force = true, render = {}) { listOf("丙", "乙") }
        advanceUntilIdle()
        assertEquals(1, hot.rows().first().rank)
        assertEquals("丙", hot.rows().first().keyword)
    }

    @Test fun backspaceRemovesAWholeJoinedEmojiOrSupplementaryCharacter() {
        for (suffix in listOf("中", "🎶", "👍🏼", "👩‍💻", "👨‍👩‍👧", "e\u0301", "☁️", "𠮷")) {
            assertEquals("搜索", SearchInput.backspace("搜索$suffix"))
        }
        assertEquals("", SearchInput.backspace(""))
    }

    @Test fun onReturnTheSameQueryRendersItsResultsWithoutAnotherRequest() = runTest {
        val words = SearchWords()
        var calls = 0
        var visible = emptyList<String>()
        fun show() = words.load(this, "猫", render = { visible = words.rows().map { it.keyword } }) {
            calls++
            listOf("猫咪")
        }
        show()
        advanceUntilIdle()
        assertEquals(listOf("猫咪"), visible)
        words.cancel()
        visible = emptyList()
        show()
        assertEquals(listOf("猫咪"), visible)
        assertEquals(1, calls)
    }

    @Test fun onReturnCancelledWorkCanRestartAndNewKeywordReplacesOldRows() = runTest {
        val words = SearchWords()
        words.load(this, "A", render = {}) { delay(1000); listOf("旧") }
        advanceTimeBy(230)
        words.cancel()
        words.load(this, "A", render = {}) { listOf("新") }
        advanceUntilIdle()
        assertEquals("新", words.rows().single().keyword)
        words.load(this, "猫", render = {}) { listOf("小猫") }
        assertTrue(words.rows().none { it.keyword == "新" })
        advanceUntilIdle()
        assertEquals("小猫", words.rows().single().keyword)
    }

    @Test fun quickTypingOnlyLoadsTheFinalTerm() = runTest {
        val words = SearchWords()
        val calls = mutableListOf<String>()
        for (key in listOf("a", "ab", "abc", "abc")) {
            words.load(this, key, render = {}) { calls.add(it); listOf(it) }
            advanceTimeBy(50)
        }
        advanceUntilIdle()
        assertEquals(listOf("abc"), calls)
    }

    @Test fun noQueryOrMediaLinksDoNotTriggerSuggestionsEvenOnRefresh() = runTest {
        val words = SearchWords()
        words.load(this, "旧", render = {}) { listOf("旧结果") }
        advanceUntilIdle()
        for (value in listOf(" ", "BV1xx411c7mD", "av123", "https://b23.tv/xx?t=71", "https://example.org/path")) {
            words.load(this, value, force = true, render = {}) { error("Unexpected request") }
            advanceUntilIdle()
            assertEquals(WordStatus.IDLE, words.status)
            assertTrue(words.rows().isEmpty())
        }
    }

    @Test fun hotRefreshKeepsLastListAndSupportsRetry() = runTest {
        val hot = SearchWords(hot = true)
        hot.load(this, "", render = {}) { listOf("热词") }
        advanceUntilIdle()
        hot.load(this, "", true, {}) { throw IOException("offline") }
        advanceUntilIdle()
        assertTrue(hot.rows().first().canRetry)
        assertEquals("热词", hot.rows().last().keyword)
        hot.load(this, "", true, {}) { listOf("新热词") }
        advanceUntilIdle()
        assertEquals("新热词", hot.rows().single().keyword)
    }

    @Test fun timedOutEmptyAndSuccessfulResponsesAreDistinct() = runTest {
        val words = SearchWords()
        words.load(this, "B", render = {}) { delay(90_000); listOf("late") }
        runCurrent()
        assertEquals(WordStatus.LOADING, words.rows().single().status)
        advanceUntilIdle()
        assertEquals(WordStatus.FAILED, words.rows().single().status)
        words.load(this, "B", true, {}) { emptyList() }
        advanceUntilIdle()
        assertEquals(WordStatus.EMPTY, words.rows().single().status)
        assertTrue(words.rows().single().canRetry)
        words.load(this, "B", true, {}) { listOf("B站") }
        advanceUntilIdle()
        assertNull(words.rows().single().status)
    }

    @Test fun historyCannotBuryNetworkMatchesOrDuplicateCaseVariants() = runTest {
        val words = SearchWords()
        words.load(this, "a", render = {}) { listOf("ABC", "A推荐", "a推荐") }
        advanceUntilIdle()
        val rows = words.rows(listOf("A1", "A2", "A3", "abc", "A4"))
        assertEquals(listOf("A1", "A2", "abc", "A推荐", "A3", "A4"), rows.map { it.keyword })
        assertTrue(rows[2].isHistory)
        assertFalse(rows[3].isHistory)
    }

    @Test fun aFailureInOneColumnDoesNotHideTheOther() = runTest {
        val hot = SearchWords(hot = true)
        val words = SearchWords()
        hot.load(this, "", render = {}) { throw IOException("offline") }
        words.load(this, "A", render = {}) { listOf("A联想") }
        advanceUntilIdle()
        assertEquals(WordStatus.FAILED, hot.status)
        assertEquals("A联想", words.rows().single().keyword)
        assertTrue(hot.rows().single().canRetry)
    }
}
