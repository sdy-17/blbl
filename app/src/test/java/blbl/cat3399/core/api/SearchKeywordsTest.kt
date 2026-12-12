package blbl.cat3399.core.api

import blbl.cat3399.core.net.BiliClient
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class SearchKeywordsTest {
    private fun response(body: String, http: Int = 200) = BiliClient.StringResponse(http, "", body)

    @Test fun publicHotwordUsesDisplayNamesAndKeepsTheFirstUniqueSpelling() = runTest {
        val requests = mutableListOf<String>()
        val source = SearchKeywords { url ->
            requests.add(url)
            response("""{"code":0,"list":[null,{"show_name":" BBC ","keyword":"ignored"},
                {"keyword":"bbc"},{"show_name":"  ","keyword":"猫"},{"keyword":"more"}]}""")
        }
        assertEquals(listOf("BBC", "猫"), source.hot(2))
        assertEquals(listOf("https://s.search.bilibili.com/main/hotword?limit=2"), requests)
    }

    @Test fun emptyMalformedAndUnavailableHotwordTrySquareOnce() = runTest {
        for (body in listOf(null, "bad", "{}", """{"code":0,"list":[]}""", """{"code":0,"list":[{}]}""")) {
            val requests = mutableListOf<String>()
            val source = SearchKeywords { url ->
                requests.add(url)
                if (requests.size == 1) response(body ?: throw IOException("timeout"))
                else response("""{"code":0,"data":{"trending":{"list":[{"keyword":"城市"}]}}}""")
            }
            assertEquals(listOf("城市"), source.hot(12))
            assertEquals(2, requests.size)
            assertEquals("https://api.bilibili.com/x/web-interface/search/square?limit=12", requests.last())
        }
    }

    @Test fun emptyBackupAndBrokenBackupAreDistinguishable() = runTest {
        assertTrue(SearchKeywords { response("""{"code":0,"list":[]}""") }.hot(12).isEmpty())
        val broken = SearchKeywords { response("""{"code":0,"list":null}""") }
        assertTrue(runCatching { broken.hot(12) }.exceptionOrNull() is IOException)
    }

    @Test fun rejectionAndRateLimitsStopAfterOneCall() = runTest {
        for (error in listOf(response("", 403), response("", 429), response("""{"code":-412}"""))) {
            var calls = 0
            val source = SearchKeywords { calls++; error }
            assertTrue(runCatching { source.hot(12) }.exceptionOrNull() is BiliApiException)
            assertEquals(1, calls)
        }
    }

    @Test fun stalledPrimaryLeavesTimeForTheSecondEndpoint() = runTest {
        val source = SearchKeywords { url ->
            if (url.contains("/main/hotword")) kotlinx.coroutines.delay(20_000)
            response("""{"code":0,"data":{"trending":{"list":[{"keyword":"备用结果"}]}}}""")
        }
        assertEquals(listOf("备用结果"), kotlinx.coroutines.withTimeout(8_000) { source.hot(12) })
    }

    @Test fun cancellationCannotTriggerAnotherRequest() = runTest {
        var calls = 0
        val source = SearchKeywords {
            calls++
            throw CancellationException("left the page")
        }
        assertTrue(runCatching { source.hot(12) }.exceptionOrNull() is CancellationException)
        assertEquals(1, calls)
    }

    @Test fun suggestionsHandleMissingFieldsAndHighlightTagsWithoutDroppingParameters() = runTest {
        val source = SearchKeywords { url ->
            val parsed = url.toHttpUrl()
            assertEquals("s.search.bilibili.com", parsed.host)
            assertEquals("/main/suggest", parsed.encodedPath)
            assertEquals("猫 & C++", parsed.queryParameter("term"))
            assertEquals("v1", parsed.queryParameter("main_ver"))
            assertEquals("suggest", parsed.queryParameter("func"))
            assertEquals("accurate", parsed.queryParameter("suggest_type"))
            assertEquals("tag", parsed.queryParameter("sub_type"))
            response("""{"code":0,"result":{"tag":[null,{"value":" Cat "},{"value":"cat"},
                {"value":null,"name":"<em class='keyword'>猫</em> 视频"},
                {"value":" ","name":"<b></b>","term":"C++"},{"term":2}]}}""")
        }
        assertEquals(listOf("Cat", "猫 视频", "C++"), source.suggest(" 猫 & C++ "))
    }

    @Test fun suggestionsOnlyTreatAnExplicitEmptyArrayAsNoMatches() = runTest {
        val empty = SearchKeywords { response("""{"code":0,"result":{"tag":[]}}""") }
        assertTrue(empty.suggest("abc").isEmpty())
        assertTrue(SearchKeywords { error("unexpected fetch") }.suggest("   ").isEmpty())
        for (body in listOf(
            """{"code":-400,"result":{"tag":[]}}""",
            """{"result":{"tag":[]}}""",
            """{"code":0,"result":{}}""",
            """{"code":0,"result":{"tag":[{"value":" "}]}}""",
        )) {
            val result = runCatching { SearchKeywords { response(body) }.suggest("abc") }
            assertTrue(result.exceptionOrNull() is IOException)
        }
    }
}
