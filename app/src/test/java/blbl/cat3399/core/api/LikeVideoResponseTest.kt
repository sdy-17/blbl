package blbl.cat3399.core.api

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LikeVideoResponseTest {
    @Test fun recognizesBothSuccessfulFormatsAndExplicitEmptyAccounts() {
        val card = """{"bvid":"BVabc","aid":123,"title":"测试","owner":{"mid":5,"name":"UP"}}"""
        for (data in listOf("[$card]", """{"list":[$card]}""")) {
            val value = VideoApi.parseSpaceLikeResponse(JSONObject("""{"code":0,"data":$data}""")).single()
            assertEquals("BVabc", value.bvid)
            assertEquals(123L, value.aid)
            assertEquals("UP", value.ownerName)
        }
        for (data in listOf("[]", "null", """{"list":[]}""", """{"list":null,"total":0}""", """{"total":0}""")) {
            assertTrue(VideoApi.parseSpaceLikeResponse(JSONObject("""{"code":0,"data":$data}""")).isEmpty())
        }
    }

    @Test fun rejectsMissingOrUnreadableResponsesAndRetainsPrivateErrorCode() {
        for (json in listOf(
            """{"code":0}""", """{"code":0,"data":{}}""", """{"code":0,"data":{"list":null,"total":2}}""",
            """{"code":0,"data":{"list":false}}""", """{"code":0,"data":[{}]}""",
        )) {
            assertThrows(IllegalStateException::class.java) { VideoApi.parseSpaceLikeResponse(JSONObject(json)) }
        }
        val denied = assertThrows(BiliApiException::class.java) {
            VideoApi.parseSpaceLikeResponse(JSONObject("""{"code":53013,"message":"未公开"}"""))
        }
        assertEquals(53013, denied.apiCode)
        assertThrows(BiliApiException::class.java) { VideoApi.parseSpaceLikeResponse(JSONObject("""{"data":[]}""")) }
    }
}
