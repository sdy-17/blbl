package blbl.cat3399.feature.login

import blbl.cat3399.core.prefs.BiliAppAuthSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.Cookie

/** Generation and polling belong to the same lifecycle job, including when refreshing a slow QR. */
internal class QrLoginFlow {
    private var job: Job? = null

    fun start(scope: CoroutineScope, block: suspend CoroutineScope.() -> Unit) {
        val previous = job
        previous?.cancel()
        job = scope.launch {
            previous?.join()
            block()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}

/** Validate the two identities together, before changing any existing login data. */
internal class QrLoginCredentials private constructor(
    val session: BiliAppAuthSession,
    val cookies: List<Cookie>,
    val mid: Long,
) {
    companion object {
        fun validate(session: BiliAppAuthSession?, cookies: List<Cookie>, nowMs: Long): QrLoginCredentials? {
            if (session == null || session.accessToken.isBlank() || session.accessToken == "null") return null
            val mid = session.mid?.takeIf { it > 0 } ?: return null
            if (session.expiresAtMs?.let { it <= nowMs } == true) return null
            val valid = cookies.filter { it.expiresAt > nowMs && it.value.isNotBlank() && it.value != "null" }
            val byName = valid.associateBy { it.name }
            if (byName.size != valid.size || "SESSDATA" !in byName || "bili_jct" !in byName) return null
            if (byName["DedeUserID"]?.value?.toLongOrNull() != mid) return null
            return QrLoginCredentials(session, valid, mid)
        }
    }
}
