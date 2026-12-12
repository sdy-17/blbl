package blbl.cat3399.feature.search

import blbl.cat3399.core.net.await
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal sealed interface SharedMedia {
    data class Video(val bvid: String, val page: Int?, val startSec: Long?, val aid: Long? = null) : SharedMedia
    data class Live(val id: Long) : SharedMedia
    data class Author(val mid: Long) : SharedMedia
    data class Season(val id: Long, val episode: Boolean) : SharedMedia
    data class ShortLink(val slug: String) : SharedMedia

    companion object {
        private val bv = Regex("[bB][vV][a-zA-Z0-9]{10}")
        private val av = Regex("av([1-9][0-9]{0,18})", RegexOption.IGNORE_CASE)
        private fun aidOf(text: String): Long? = av.matchEntire(text)?.groupValues?.get(1)?.toLongOrNull()
        private val link = Regex("""https?://[^\s，。；！、【】<>《》]+""", RegexOption.IGNORE_CASE)
        private val shortSlug = Regex("[a-zA-Z0-9_-]{1,48}")

        fun parse(input: String): SharedMedia? {
            val text = input.trim()
            if (bv.matches(text)) return Video("BV" + text.drop(2), null, null)
            aidOf(text)?.let { return Video("", null, null, it) }
            val raw = link.find(text)?.value ?: "https://$text"
            val url = raw.trimEnd(')', '）', ',', '.', '"').toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            val path = url.pathSegments
            val first = path.first()
            val id = first.toLongOrNull()?.takeIf { it > 0 }
            return when (url.host) {
                "b23.tv" -> first.takeIf(shortSlug::matches)?.let(::ShortLink)
                "live.bilibili.com" -> id?.let(::Live)
                "space.bilibili.com" -> id?.let(::Author)
                "bilibili.com", "www.bilibili.com", "m.bilibili.com" -> when (first) {
                    "video" -> {
                        val code = path.getOrNull(1) ?: return null
                        val aid = aidOf(code)
                        if (aid == null && !bv.matches(code)) return null
                        Video(if (aid == null) "BV" + code.drop(2) else "",
                            url.queryParameter("p")?.toIntOrNull()?.takeIf { it in 1..10000 },
                            url.queryParameter("t")?.toLongOrNull()?.takeIf { it in 0..604800L }, aid)
                    }
                    "bangumi" -> {
                        if (path.getOrNull(1) != "play") return null
                        val value = path.getOrNull(2) ?: return null
                        if (!value.startsWith("ep") && !value.startsWith("ss")) return null
                        value.drop(2).toLongOrNull()?.takeIf { it > 0 }?.let { Season(it, value.startsWith("ep")) }
                    }
                    else -> null
                }
                else -> null
            }
        }

        private val shortClient by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .callTimeout(6, TimeUnit.SECONDS).build()
        }

        // Never forward a session cookie or follow an arbitrary Location from a shortened link.
        suspend fun expand(short: ShortLink): SharedMedia? {
            if (!shortSlug.matches(short.slug)) return null
            val request = Request.Builder().url("https://b23.tv/" + short.slug).build()
            return shortClient.newCall(request).await().use { response ->
                val location = response.header("Location") ?: return null
                if (!response.isRedirect) return null
                parse(location).takeUnless { it is ShortLink }
            }
        }
    }
}
