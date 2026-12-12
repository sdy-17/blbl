package blbl.cat3399.feature.login

import blbl.cat3399.core.prefs.BiliAppAuthSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QrLoginFlowTest {
    private val now = 100_000L
    private val session = BiliAppAuthSession(
        accessToken = "token", refreshToken = null, mid = 123L, expiresInSec = 600L,
        issuedAtMs = now, expiresAtMs = now + 600_000L, appKey = "test", mobiApp = null,
        platform = null, localId = null, isNew = null, ssoUrls = emptyList(),
        cookieDomains = emptyList(), rawDataJson = "{}",
    )

    private fun cookie(key: String, value: String, expiry: Long = now + 60_000L) =
        Cookie.Builder().name(key).value(value).domain("bilibili.com").path("/").expiresAt(expiry).build()

    private val cookies = listOf(cookie("SESSDATA", "session"), cookie("bili_jct", "csrf"), cookie("DedeUserID", "123"))

    @Test
    fun incompleteResponseCannotBeCombinedWithAnExistingSession() {
        assertNull(QrLoginCredentials.validate(null, cookies, now))
        assertNull(QrLoginCredentials.validate(session.copy(accessToken = ""), cookies, now))
        assertNull(QrLoginCredentials.validate(session.copy(mid = null), cookies, now))
        assertNull(QrLoginCredentials.validate(session.copy(mid = 456L), cookies, now))
        cookies.forEach { missing ->
            assertNull(QrLoginCredentials.validate(session, cookies - missing, now))
        }
    }

    @Test
    fun onlyAcceptsUnambiguousLiveSessionCookies() {
        assertNull(QrLoginCredentials.validate(session, cookies + cookie("DedeUserID", "456"), now))
        assertNull(QrLoginCredentials.validate(session.copy(expiresAtMs = now), cookies, now))
        assertNull(QrLoginCredentials.validate(session, cookies.drop(1) + cookie("SESSDATA", "expired", now), now))
        val valid = QrLoginCredentials.validate(session, cookies, now)
        assertEquals(123L, valid?.mid)
        assertEquals(cookies, valid?.cookies)
    }

    @Test
    fun refreshingDuringGenerationOrPollingOnlyCommitsTheNewestLogin() = runTest {
        val flow = QrLoginFlow()
        val generated = mutableListOf<Int>()
        val loggedIn = mutableListOf<Int>()
        fun start(id: Int, generateMs: Long) {
            flow.start(this) {
                delay(generateMs)
                generated += id
                delay(2_000)
                loggedIn += id
            }
        }
        start(1, 1_000)
        runCurrent()
        start(2, 0)
        runCurrent()
        start(3, 0)
        advanceUntilIdle()
        assertEquals(listOf(2, 3), generated)
        assertEquals(listOf(3), loggedIn)
    }

    @Test
    fun clearingLoginCancelsPendingConfirmation() = runTest {
        val flow = QrLoginFlow()
        var saved: Long? = null
        flow.start(this) {
            delay(2000)
            saved = QrLoginCredentials.validate(session, cookies, now)?.mid
        }
        runCurrent()
        flow.cancel()
        advanceUntilIdle()
        assertNull(saved)
    }
}
