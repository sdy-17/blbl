package blbl.cat3399.core.api

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class BrowsePageDataTest {
    private val readers = listOf(BiliApi::requireBangumiData, BiliApi::requireFollowingsData, BiliApi::requireArchiveData)

    @Test fun cinemaRequiresResultAndPreservesValidEmptyPages() {
        val empty = JSONObject("""{"modules":[],"has_next":0}""")
        assertSame(empty, BiliApi.requireCinemaData(JSONObject().put("code", 0).put("result", empty)))
        assertThrows(IllegalStateException::class.java) {
            BiliApi.requireCinemaData(JSONObject().put("code", 0).put("data", empty))
        }
        assertThrows(IllegalStateException::class.java) {
            BiliApi.requireCinemaData(JSONObject("""{"code":0,"result":{"modules":null,"has_next":1}}"""))
        }
        assertThrows(BiliApiException::class.java) {
            BiliApi.requireCinemaData(JSONObject().put("code", -101).put("result", empty))
        }
    }

    @Test fun preserveServerErrorCodesAndRejectMissingPayloads() {
        for (read in readers) {
            val error = assertThrows(BiliApiException::class.java) {
                read(JSONObject("""{"code":-101,"msg":"请先登录"}"""))
            }
            assertEquals(-101, error.apiCode)
            assertEquals("请先登录", error.apiMessage)
            assertThrows(BiliApiException::class.java) { read(JSONObject("{}")) }
            for (json in listOf("""{"code":0}""", """{"code":0,"data":null}""", """{"code":0,"data":{}}""")) {
                assertThrows(IllegalStateException::class.java) { read(JSONObject(json)) }
            }
        }
    }

    @Test fun ordinaryAndNullableEmptyListsAreValid() {
        val valid = listOf(
            listOf("""{"modules":[]}""", """{"modules":null,"has_next":0}""", """{"modules":[{}]}"""),
            listOf("""{"list":[]}""", """{"list":null,"total":0}""", """{"total":0}""", """{"list":[{"mid":1}]}"""),
            listOf(
                """{"list":{"vlist":[]}}""", """{"list":{"vlist":null},"page":{"count":0}}""",
                """{"page":{"count":0}}""", """{"list":{"vlist":[{"aid":1}]}}""",
            ),
        )
        for ((read, examples) in readers.zip(valid)) {
            for (example in examples) {
                val data = JSONObject(example)
                assertSame(data, read(JSONObject().put("code", 0).put("data", data)))
            }
        }
    }

    @Test fun brokenListsDoNotLookLikeAnEmptyRefresh() {
        val invalid = listOf(
            listOf("""{"modules":null,"has_next":1}""", """{"modules":"bad"}"""),
            listOf("""{"list":null,"total":2}""", """{"list":"bad","total":0}"""),
            listOf("""{"list":{"vlist":null},"page":{"count":2}}""", """{"list":{"vlist":{}}}"""),
        )
        for ((read, examples) in readers.zip(invalid)) {
            for (example in examples) {
                assertThrows(IllegalStateException::class.java) {
                    read(JSONObject().put("code", 0).put("data", JSONObject(example)))
                }
            }
        }
    }
}
