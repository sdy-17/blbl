package blbl.cat3399.feature.player

/** A resolved cid does not mean the engine has started that video. Only report after actual playback. */
internal class PlaybackProgressGate {
    private var owner: String? = null
    private var installedCid = -1L
    private var started = false

    fun reset(profile: String) {
        owner = profile
        installedCid = -1L
        started = false
    }

    fun installed(cid: Long) {
        installedCid = cid
        started = false
    }

    fun playing(cid: Long) {
        if (cid > 0L && cid == installedCid) started = true
    }

    fun canReport(cid: Long, profile: String): Boolean =
        started && cid == installedCid && owner == profile
}
