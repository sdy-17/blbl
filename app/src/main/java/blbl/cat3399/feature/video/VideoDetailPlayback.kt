package blbl.cat3399.feature.video

import blbl.cat3399.core.api.video.VideoPlayResume
import blbl.cat3399.core.api.video.VideoResumeTimeUnit
import blbl.cat3399.feature.player.resolveInitialResumePosition
import blbl.cat3399.feature.player.resumeCandidateOf
import blbl.cat3399.feature.player.resumeHistoryMatchesCurrentCid

internal data class VideoDetailCardProgress(val owner: String, val cid: Long?, val seconds: Long) {
    fun forProfile(profile: String): VideoPlayResume? {
        if (owner != profile || owner.isBlank() || owner == "guest") return null
        if (seconds !in 5L..(Long.MAX_VALUE / 1000L)) return null
        return VideoPlayResume(seconds, VideoResumeTimeUnit.SECONDS, cid)
    }
}

internal data class VideoDetailPlayback(
    val durationMs: Long? = null,
    val positionMs: Long? = null,
) {
    val progressPermille: Int?
        get() {
            val duration = durationMs?.takeIf { it > 0L } ?: return null
            val position = positionMs ?: return null
            return (position.toDouble() * 1000 / duration).toInt().coerceIn(1, 1000)
        }

    // Follow the player's CID checks, time units and start/end thresholds.
    fun withHistory(
        cid: Long,
        multiPage: Boolean,
        resume: VideoPlayResume?,
        fallback: VideoPlayResume? = null,
    ): VideoDetailPlayback {
        fun matches(item: VideoPlayResume) = cid > 0 && resumeHistoryMatchesCurrentCid(cid, item.lastCid, multiPage)
        // A newer matching record, even at the end of the video, supersedes the listing.
        val history = resume?.takeIf(::matches) ?: fallback?.takeIf(::matches)
        val candidate = history?.let { resumeCandidateOf(it, "detail") }
        return copy(positionMs = candidate?.let { resolveInitialResumePosition(it, durationMs)?.positionMs })
    }
}
