package blbl.cat3399.feature.login

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.annotation.StringRes
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.R
import blbl.cat3399.core.image.makeQr
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.AppSigner
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.net.WebCookieMaintainer
import blbl.cat3399.core.prefs.BiliAppAuthSession
import blbl.cat3399.core.ui.BaseActivity
import blbl.cat3399.core.ui.Immersive
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.databinding.ActivityQrLoginBinding
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import org.json.JSONObject

class QrLoginActivity : BaseActivity() {
    private lateinit var binding: ActivityQrLoginBinding
    private val loginFlow = QrLoginFlow()
    private val tvLoginLocalId = "0"
    private val tvLoginPlatform = "android"
    private val tvLoginMobiApp = "android_hd"
    private val tvLoginUserAgent =
        "Mozilla/5.0 BiliDroid/2.0.1 (bbcallen@gmail.com) os/android model/android_hd mobi_app/android_hd " +
            "build/2001100 channel/master innerVer/2001100 osVer/15 network/2"
    private val passportHeaders =
        mapOf(
            "Referer" to "https://passport.bilibili.com/",
            "Origin" to "https://passport.bilibili.com",
        )
    private fun tvHeaders(): Map<String, String> {
        return buildMap {
            putAll(passportHeaders)
            put("buvid", BiliClient.prefs.deviceBuvid)
            put("env", "prod")
            put("app-key", "android_hd")
            put("User-Agent", tvLoginUserAgent)
            put("x-bili-trace-id", "11111111111111111111111111111111:1111111111111111:0:0")
            put("x-bili-aurora-eid", "")
            put("x-bili-aurora-zone", "")
            put("bili-http-engine", "cronet")
            put("content-type", "application/x-www-form-urlencoded; charset=utf-8")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQrLoginBinding.inflate(layoutInflater.cloneInUserScale(this))
        setContentView(binding.root)
        Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)

        binding.tvDebug.visibility = View.GONE
        binding.tvStatus.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        binding.tvStatus.setLineSpacing(0f, 1.15f)
        binding.btnRefresh.setOnClickListener { startFlow() }
        binding.btnClear.setOnClickListener {
            loginFlow.cancel()
            binding.ivQr.setImageDrawable(null)
            var cleared = false
            AppPopup.confirm(
                context = this,
                title = getString(R.string.clear_login_title),
                message = getString(R.string.clear_login_message),
                positiveText = getString(R.string.action_clear_all),
                negativeText = getString(R.string.action_cancel),
                onPositive = {
                    cleared = true
                    BiliClient.accounts.clearAllAccountsAndCurrentSession(
                        appPrefs = BiliClient.prefs,
                        cookies = BiliClient.cookies,
                    )
                    showStatus(R.string.login_cleared)
                },
                onDismiss = { if (!cleared && !isFinishing && !isDestroyed) startFlow() },
            )
        }

        startFlow()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && currentFocus == null && isNavKey(event.keyCode)) {
            binding.btnRefresh.post { binding.btnRefresh.requestFocus() }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        if (currentFocus == null) {
            binding.btnRefresh.post { binding.btnRefresh.requestFocus() }
        }
    }

    override fun onDestroy() {
        loginFlow.cancel()
        super.onDestroy()
    }

    private fun showStatus(@StringRes message: Int) {
        val text = getString(message)
        if (binding.tvStatus.text != text) binding.tvStatus.text = text
    }

    private fun startFlow() {
        binding.ivQr.setImageDrawable(null)
        showStatus(R.string.login_loading)
        loginFlow.start(lifecycleScope) {
            try {
                val genParams =
                    AppSigner.signQuery(
                        mapOf(
                            "local_id" to tvLoginLocalId,
                            "platform" to tvLoginPlatform,
                            "mobi_app" to tvLoginMobiApp,
                        ),
                    )
                val genUrl =
                    BiliClient.withQuery(
                        "https://passport.bilibili.com/x/passport-tv-login/qrcode/auth_code",
                        genParams,
                    )
                val genRaw =
                    BiliClient.requestString(
                        genUrl,
                        method = "POST",
                        headers = tvHeaders(),
                        noCookies = true,
                    )
                val gen = withContext(Dispatchers.Default) { JSONObject(genRaw) }
                val data = gen.optJSONObject("data") ?: JSONObject()
                val url = (data.opt("url") as? String).orEmpty().trim()
                val authCode = (data.opt("auth_code") as? String).orEmpty().trim()
                check(gen.optInt("code", -1) == 0 && url.isNotBlank() && authCode.isNotBlank())
                AppLog.i("QrLogin", "tv generate ok")
                val qrSizePx = targetQrSizePx()
                val bmp = withContext(Dispatchers.Default) { makeQr(url, qrSizePx) }
                binding.ivQr.setImageBitmap(bmp)
                showStatus(R.string.login_scan)
                poll(authCode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("QrLogin", "login failed error=${e.javaClass.simpleName}")
                binding.ivQr.setImageDrawable(null)
                showStatus(if (e is IOException) R.string.login_network_failed else R.string.login_failed)
            }
        }
    }

    private fun targetQrSizePx(): Int {
        val viewSize = min(binding.ivQr.width, binding.ivQr.height)
        val paddingX = binding.ivQr.paddingLeft + binding.ivQr.paddingRight
        val paddingY = binding.ivQr.paddingTop + binding.ivQr.paddingBottom
        val padding = max(paddingX, paddingY)
        val computed = (viewSize - padding).coerceAtLeast(1)
        return if (viewSize > 0) computed.coerceIn(720, 1200) else 900
    }

    private suspend fun poll(key: String) {
        val pollBase = "https://passport.bilibili.com/x/passport-tv-login/qrcode/poll"
        while (true) {
            currentCoroutineContext().ensureActive()
            val json = try {
                val params = AppSigner.signQuery(mapOf("auth_code" to key, "local_id" to tvLoginLocalId))
                val url = BiliClient.withQuery(pollBase, params)
                // A stale or malformed response must not update the active session via Set-Cookie.
                val raw = BiliClient.requestString(url, method = "POST", headers = tvHeaders(), noCookies = true)
                withContext(Dispatchers.Default) { JSONObject(raw) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("QrLogin", "poll failed error=${e.javaClass.simpleName}")
                showStatus(R.string.login_retrying)
                delay(2000)
                continue
            }
            when (json.optInt("code", -1)) {
                86101, 86039 -> showStatus(R.string.login_scan)
                86090 -> showStatus(R.string.login_confirm)
                86038 -> {
                    binding.ivQr.setImageDrawable(null)
                    showStatus(R.string.login_expired)
                    return
                }
                0 -> {
                    val credentials = json.optJSONObject("data")?.let(::parseCredentials)
                    currentCoroutineContext().ensureActive()
                    if (isFinishing || isDestroyed) return
                    binding.ivQr.setImageDrawable(null)
                    if (credentials == null) {
                        showStatus(R.string.login_incomplete)
                        return
                    }
                    installCredentials(credentials)
                    showStatus(R.string.login_success)
                    binding.btnRefresh.isEnabled = false
                    binding.btnClear.isEnabled = false
                    // Playback retries device maintenance. Do not strand a successful login on slow Wi-Fi.
                    withTimeoutOrNull(2_500L) {
                        WebCookieMaintainer.ensureWebFingerprintCookies()
                        currentCoroutineContext().ensureActive()
                        WebCookieMaintainer.ensureBuvidActiveOncePerDay()
                    }
                    delay(800)
                    finish()
                    return
                }
                else -> showStatus(R.string.login_status_unknown)
            }
            delay(2000)
        }
    }

    private fun parseCredentials(data: JSONObject): QrLoginCredentials? {
        val nowMs = System.currentTimeMillis()
        val session = BiliAppAuthSession.fromTvLoginData(
            data = data,
            appKey = AppSigner.APP_KEY_ANDROID_HD,
            mobiApp = tvLoginMobiApp,
            platform = tvLoginPlatform,
            localId = tvLoginLocalId,
            issuedAtMs = nowMs,
        ) ?: return null
        val rows = data.optJSONObject("cookie_info")?.optJSONArray("cookies") ?: return null
        val cookies = buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                if (row.isNull("name") || row.isNull("value")) continue
                val name = row.optString("name", "").trim()
                val value = row.optString("value", "").trim()
                if (name.isBlank() || value.isBlank()) continue
                val expiresSec = row.optLong("expires", 0L)
                val expiresMs = if (expiresSec > 0) expiresSec * 1000L else nowMs + 180L * 86_400_000L
                val cookie = Cookie.Builder().name(name).value(value)
                    .domain("bilibili.com").path("/").expiresAt(expiresMs)
                if (row.optInt("http_only", 0) == 1) cookie.httpOnly()
                if (row.optInt("secure", 0) == 1) cookie.secure()
                add(cookie.build())
            }
        }
        return QrLoginCredentials.validate(session, cookies, nowMs)
    }

    private fun installCredentials(login: QrLoginCredentials) {
        val prefs = BiliClient.prefs
        val store = BiliClient.cookies
        val accounts = BiliClient.accounts
        val previousSession = prefs.exportCredentialsSnapshotJson()
        val previousCookies = store.exportSnapshotJson()
        val previousAccounts = accounts.exportBackupJson()
        val fingerprints = listOf("buvid3", "buvid4", "b_nut").mapNotNull(store::getCookie)
        try {
            // Keep the target account's local settings when renewing it, never another user's.
            val target = accounts.accounts().firstOrNull { it.mid == login.mid }
            if (target == null) {
                accounts.saveCurrentSessionAsActive(prefs, store)
                prefs.replaceCredentialsFromSnapshotJson(JSONObject())
            } else if (!target.isActive) {
                checkNotNull(accounts.switchToAccount(target.id, prefs, store))
            }
            prefs.appAuthSession = login.session
            prefs.webRefreshToken = null
            prefs.webCookieRefreshCheckedEpochDay = -1L
            prefs.biliTicketCheckedEpochDay = -1L
            prefs.gaiaVgateVVoucher = null
            prefs.gaiaVgateVVoucherSavedAtMs = -1L
            store.clearAll()
            store.upsertAll(fingerprints + login.cookies)
            checkNotNull(accounts.saveCurrentSessionAsActive(prefs, store, mid = login.mid))
        } catch (e: Exception) {
            accounts.replaceAllFromBackupJson(previousAccounts)
            prefs.replaceCredentialsFromSnapshotJson(previousSession)
            store.replaceAllFromJson(previousCookies, sync = true)
            throw e
        }
    }

    private fun isNavKey(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_TAB,
            -> true

            else -> false
        }
    }
}
