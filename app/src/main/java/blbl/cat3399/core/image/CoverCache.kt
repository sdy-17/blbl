package blbl.cat3399.core.image

import blbl.cat3399.BlblApp
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.net.awaitBody
import blbl.cat3399.core.net.readLimited
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

/** Only anonymous, content-addressed public artwork can enter the optional HTTP cache. */
internal object CoverPolicy {
    private val host = Regex("i[0-9]+\\.hdslb\\.com")
    private val path = Regex(
        "/bfs/(?:archive|bangumi/image|bangumi|pgc/image)/[a-fA-F0-9]{32,64}\\." +
            "(?:jpg|jpeg|png|webp)(?:@[0-9]{2,4}w_[0-9]{2,4}h_1c\\.webp)?",
    )

    fun eligible(url: HttpUrl): Boolean =
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            url.query == null && url.fragment == null && host.matches(url.host) && path.matches(url.encodedPath)

    fun reusable(response: Response): Boolean {
        val r = response.request
        val control = response.cacheControl
        return response.code == 200 && eligible(r.url) && r.header("Cookie") == null &&
            r.header("Authorization") == null && response.header("Set-Cookie") == null &&
            response.header("Content-Type")?.startsWith("image/", ignoreCase = true) == true &&
            !control.noStore && !control.noCache && !control.isPrivate
    }
}

/** The HTTP client owns the journal, eviction, validators and expiry; never recursively delete a live journal. */
internal object CoverCache {
    const val DIRECTORY = "public_covers"
    private val generation = AtomicLong()
    private val disk by lazy { Cache(File(BlblApp.instance.cacheDir, DIRECTORY), 64L * 1024 * 1024) }
    private data class Ticket(val generation: Long)
    private val transport by lazy {
        BiliClient.cdnOkHttp.newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(disk)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val response = chain.proceed(request)
                if (request.tag(Ticket::class.java)?.generation == generation.get() &&
                    enabled() && CoverPolicy.reusable(response)
                ) response else response.newBuilder().header("Cache-Control", "no-store").build()
            }
            .build()
    }

    private fun enabled(): Boolean = BiliClient.prefs.coverCacheEnabled && !BiliClient.prefs.privateViewing

    suspend fun bytes(url: String, limit: Int): ByteArray {
        val stamp = generation.get()
        val http = if (BiliClient.prefs.coverCacheEnabled) url.toHttpUrlOrNull() else null
        if (http == null || !CoverPolicy.eligible(http) || !enabled()) {
            return BiliClient.getBytes(url, maxBytes = limit)
        }
        return withContext(Dispatchers.IO) {
            val request = Request.Builder().url(http).tag(Ticket::class.java, Ticket(stamp)).build()
            transport.newCall(request).awaitBody { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body?.readLimited(limit) ?: throw IOException("Missing image body")
            }
        }
    }

    /** On IO. In-flight responses from before clear must not put an old entry back. */
    fun clear() {
        generation.incrementAndGet()
        disk.evictAll()
    }
}
