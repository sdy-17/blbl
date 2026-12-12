package blbl.cat3399.feature.following

import blbl.cat3399.core.api.BiliApiException
import org.json.JSONObject

/** Null means an explicit logout or account change. Other errors leave the last same-account list intact. */
internal fun followingSessionMid(nav: JSONObject, profile: String): Long? {
    val code = nav.optInt("code", -1)
    if (code == -101) return null
    if (code != 0) throw BiliApiException(code, nav.optString("message", nav.optString("msg", "")))
    val data = nav.optJSONObject("data") ?: error("nav_missing_data")
    check(data.has("isLogin") && !data.isNull("isLogin")) { "nav_missing_login_status" }
    if (!data.getBoolean("isLogin")) return null
    val mid = data.optLong("mid").takeIf { it > 0 } ?: error("nav_missing_mid")
    return mid.takeUnless { profile.startsWith("mid:") && profile != "mid:$mid" }
}
