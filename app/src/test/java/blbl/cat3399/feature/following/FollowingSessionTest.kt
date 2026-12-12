package blbl.cat3399.feature.following

import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FollowingSessionTest {
    @Test fun onlyExplicitLogoutOrAnotherAccountRequiresLogin() {
        val loggedIn = JSONObject("""{"code":0,"data":{"isLogin":true,"mid":123}}""")
        assertEquals(123L, followingSessionMid(loggedIn, "mid:123"))
        assertNull(followingSessionMid(loggedIn, "mid:456"))
        assertNull(followingSessionMid(JSONObject("""{"code":-101}"""), "mid:123"))
        assertNull(followingSessionMid(JSONObject("""{"code":0,"data":{"isLogin":false}}"""), "mid:123"))
        assertThrows(BiliApiException::class.java) {
            followingSessionMid(JSONObject("""{"code":-412}"""), "mid:123")
        }
        assertThrows(IllegalStateException::class.java) {
            followingSessionMid(JSONObject("""{"code":0,"data":{}}"""), "mid:123")
        }
    }

    @Test fun dynamicBusinessErrorsAndBrokenResponsesAreNotEmptyFeeds() {
        val error = assertThrows(BiliApiException::class.java) {
            BiliApi.requireDynamicFeedData(JSONObject("""{"code":-101,"message":"登录已失效"}"""))
        }
        assertEquals(-101, error.apiCode)
        assertEquals("登录已失效", error.apiMessage)
        for (json in listOf("""{"code":0}""", """{"code":0,"data":{}}""", """{"code":0,"data":{"items":"bad"}}""")) {
            assertThrows(IllegalStateException::class.java) { BiliApi.requireDynamicFeedData(JSONObject(json)) }
        }
        val empty = BiliApi.requireDynamicFeedData(JSONObject("""{"code":0,"data":{"items":[]}}"""))
        assertEquals(0, empty.getJSONArray("items").length())
        val nullable = BiliApi.requireDynamicFeedData(JSONObject("""{"code":0,"data":{"items":null,"has_more":false}}"""))
        assertNull(nullable.optJSONArray("items"))
    }
}
