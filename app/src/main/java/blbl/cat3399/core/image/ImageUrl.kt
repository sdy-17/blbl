package blbl.cat3399.core.image

import blbl.cat3399.core.net.BiliClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object ImageUrl {
    private fun imageQuality(): String = runCatching { BiliClient.prefs.imageQuality }.getOrDefault("medium")

    private fun normalize(url: String): String {
        val u = url.trim()
        val fixed = when {
            u.startsWith("//") -> "https:$u"
            u.startsWith("http://") -> "https://" + u.removePrefix("http://")
            else -> u
        }
        return fixed
    }

    private fun resized(url: String?, suffix: String): String? {
        val u = url ?: return null
        if (u.isBlank()) return null
        val normalized = normalize(u)
        val httpUrl = normalized.toHttpUrlOrNull() ?: return normalized
        val host = httpUrl.host.lowercase()
        val supportsResize =
            (host == "hdslb.com" ||
                host.endsWith(".hdslb.com") ||
                host == "biliimg.com" ||
                host.endsWith(".biliimg.com")) &&
                httpUrl.encodedPath.contains("/bfs/")
        if (!supportsResize) return normalized

        val queryIndex = normalized.indexOf('?')
        val base = if (queryIndex >= 0) normalized.substring(0, queryIndex) else normalized
        val query = if (queryIndex >= 0) normalized.substring(queryIndex) else ""
        if (base.contains("@")) return normalized
        return base + suffix + query
    }

    fun cover(url: String?): String? {
        val suffix = when (imageQuality()) {
            "small" -> "@320w_180h_1c.webp"
            "large" -> "@640w_360h_1c.webp"
            else -> "@480w_270h_1c.webp"
        }
        return resized(url, suffix)
    }

    /** Preserve original aspect ratio inside a 16:9 box so portrait covers are not cropped. */
    fun coverContain(url: String?): String? {
        val suffix = when (imageQuality()) {
            "small" -> "@320w_180h.webp"
            "large" -> "@640w_360h.webp"
            else -> "@480w_270h.webp"
        }
        return resized(url, suffix)
    }

    fun poster(url: String?): String? {
        val suffix = when (imageQuality()) {
            "small" -> "@240w_340h_1c.webp"
            "large" -> "@480w_680h_1c.webp"
            else -> "@360w_510h_1c.webp"
        }
        return resized(url, suffix)
    }

    fun avatar(url: String?): String? = resized(url, "@80w_80h_1c.webp")

    fun commentThumbnail(url: String?): String? {
        val suffix = when (imageQuality()) {
            "small" -> "@320w_240h_1c.webp"
            "large" -> "@640w_480h_1c.webp"
            else -> "@480w_360h_1c.webp"
        }
        return resized(url, suffix)
    }
}

internal fun normalizeImageUrl(url: String?): String? {
    val raw = url?.trim().takeIf { !it.isNullOrBlank() } ?: return null
    if (raw.startsWith("//")) return "https:$raw"
    if (!raw.startsWith("http://")) return raw

    val host = raw.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
    val isBiliCdn =
        host == "hdslb.com" ||
            host.endsWith(".hdslb.com") ||
            host == "biliimg.com" ||
            host.endsWith(".biliimg.com") ||
            host == "bilibili.com" ||
            host.endsWith(".bilibili.com") ||
            host == "bilivideo.com" ||
            host.endsWith(".bilivideo.com") ||
            host == "bilivideo.cn" ||
            host.endsWith(".bilivideo.cn")
    return if (isBiliCdn) raw.replaceFirst("http://", "https://") else raw
}
