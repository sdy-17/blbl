package blbl.cat3399.feature.player

import android.os.Bundle

/** Only the first load of an explicitly restored player receives these marks. */
internal data class SavedPlaybackLoop(
    val bvid: String,
    val aid: Long?,
    val cid: Long,
    val epId: Long?,
    val startMs: Long,
    val endMs: Long?,
) {
    fun restore(
        loop: PlaybackLoop,
        resolvedBvid: String,
        resolvedAid: Long?,
        resolvedCid: Long,
        resolvedEpId: Long?,
        durationMs: Long?,
    ): Boolean {
        if (cid <= 0 || cid != resolvedCid || epId != resolvedEpId || durationMs == null) return false
        val compareBvid = bvid.isNotBlank() && resolvedBvid.isNotBlank()
        val compareAid = aid != null && resolvedAid != null
        if (!compareBvid && !compareAid) return false
        if ((compareBvid && bvid != resolvedBvid) || (compareAid && aid != resolvedAid)) return false
        if (!loop.markStart(startMs, durationMs)) return false
        if (endMs != null && !loop.markEnd(endMs, durationMs)) {
            loop.clear()
            return false
        }
        return true
    }
}

/** Stored in the Activity's state or the private engine-switch Intent, never in global preferences. */
internal data class PlaybackSessionState(
    val option: SleepOption,
    val deadlineMs: Long,
    val timerPaused: Boolean,
    val loop: SavedPlaybackLoop?,
) {
    fun toBundle() = Bundle().apply {
        putString("timer", option.name)
        putLong("deadline", deadlineMs)
        putBoolean("paused", timerPaused)
        loop?.let {
            putString("bvid", it.bvid)
            it.aid?.let { aid -> putLong("aid", aid) }
            putLong("cid", it.cid)
            it.epId?.let { epId -> putLong("ep", epId) }
            putLong("a", it.startMs)
            it.endMs?.let { end -> putLong("b", end) }
        }
    }

    companion object {
        fun fromBundle(data: Bundle): PlaybackSessionState {
            val option = SleepOption.entries.firstOrNull { it.name == data.getString("timer") } ?: SleepOption.OFF
            val loop = if (!data.containsKey("a")) null else SavedPlaybackLoop(
                bvid = data.getString("bvid").orEmpty(),
                aid = data.getLong("aid").takeIf { it > 0L },
                cid = data.getLong("cid"),
                epId = data.getLong("ep").takeIf { it > 0L },
                startMs = data.getLong("a"),
                endMs = data.getLong("b").takeIf { data.containsKey("b") },
            )
            return PlaybackSessionState(option, data.getLong("deadline"), data.getBoolean("paused"), loop)
        }
    }
}
