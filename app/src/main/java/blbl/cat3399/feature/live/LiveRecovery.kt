package blbl.cat3399.feature.live

import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import java.io.IOException

/** A brief READY event between disconnects must not give a failing stream an infinite retry budget. */
internal class LiveRetryBudget {
    private var used = 0
    private var playingSince: Long? = null

    fun reset() {
        used = 0
        playingSince = null
    }

    fun onPlayingChanged(playing: Boolean, nowMs: Long) {
        if (playing) {
            if (playingSince == null) playingSince = nowMs
        } else {
            if (playingSince?.let { nowMs - it >= 30_000L } == true) used = 0
            playingSince = null
        }
    }

    fun nextDelaySeconds(nowMs: Long): Int? {
        onPlayingChanged(false, nowMs)
        if (used >= MAX_RETRIES) return null
        val seconds = 1 shl used
        used++
        return seconds
    }

    companion object {
        const val MAX_RETRIES = 4
    }
}

/** API errors carry no CDN alternatives. Avoid retrying permissions, rate limits and business errors. */
internal fun isTransientLiveRequestFailure(error: Throwable): Boolean {
    if (error !is IOException || error is BiliApiException) return false
    val message = error.message.orEmpty()
    if (!message.startsWith("HTTP ")) return true
    val code = message.substringAfter("HTTP ").toIntOrNull() ?: return false
    return code == 408 || code in 500..599
}

internal data class LiveLineCatalog(
    val room: Long,
    val targetQn: Int,
    val highBitrate: Boolean,
    val fetchedAtMs: Long,
    val play: BiliApi.LivePlayUrl,
) {
    fun canReuse(room: Long, qn: Int, highBitrate: Boolean, nowMs: Long): Boolean =
        room == this.room && qn == targetQn && highBitrate == this.highBitrate &&
            nowMs - fetchedAtMs in 0L until 30_000L
}

/** Origins are listed before signed URLs. Once on a signed line, stay within that group. */
internal fun nextLiveLineIndex(lines: List<BiliApi.LivePlayLine>, currentIndex: Int, preferSigned: Boolean): Int? {
    if (lines.size < 2 || currentIndex !in lines.indices) return null
    val signedStart = lines.indexOfFirst { '?' in it.url }
    val next = when {
        signedStart < 0 -> (currentIndex + 1) % lines.size
        currentIndex < signedStart && preferSigned -> signedStart
        currentIndex < lines.lastIndex -> currentIndex + 1
        else -> signedStart
    }
    return next.takeUnless { it == currentIndex }
}
