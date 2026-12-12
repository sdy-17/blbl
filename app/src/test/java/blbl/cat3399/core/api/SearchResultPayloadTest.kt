package blbl.cat3399.core.api

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultPayloadTest {
    private fun parse(data: String, page: Int = 1) =
        SearchApi.parseResultPage(JSONObject().put("code", 0).put("data", JSONObject(data)), page, SearchApi::parseSearchUsers)

    @Test fun explicitEmptyAndEndOfPaginationAreNotErrors() {
        for (data in listOf(
            """{"result":[]}""", """{"result":null,"numResults":0}""", """{"numResults":0}""",
            """{"result":null,"numPages":0}""",
        )) {
            assertTrue(parse(data).items.isEmpty())
        }
        assertTrue(parse("""{"result":null,"numPages":2,"numResults":38}""", page = 3).items.isEmpty())
    }

    @Test fun malformedPayloadCannotReplaceUsableSearchResults() {
        for (raw in listOf(
            """{"code":0}""", """{"code":0,"data":null}""", """{"code":0,"data":{}}""",
            """{"code":0,"data":{"result":null,"numResults":3}}""", """{"code":0,"data":{"result":{},"numResults":0}}""",
            """{"code":0,"data":{"result":[{},null]}}""",
        )) {
            assertThrows(IllegalStateException::class.java) {
                SearchApi.parseResultPage(JSONObject(raw), 1, SearchApi::parseSearchUsers)
            }
        }
        val rejection = assertThrows(BiliApiException::class.java) {
            SearchApi.parseResultPage(JSONObject("""{"code":-101,"message":"需要登录"}"""), 1, SearchApi::parseSearchUsers)
        }
        assertEquals(-101, rejection.apiCode)
    }

    @Test fun mixedRowsKeepReadableCardsAndPagination() {
        val data = parse("""{"page":2,"numPages":5,"numResults":90,"result":[{},{"mid":2,"uname":"首页"}]}""")
        assertEquals(2L, data.items.single().mid)
        assertEquals(2, data.page)
        assertEquals(5, data.pages)
        assertEquals(90, data.total)
    }
}
