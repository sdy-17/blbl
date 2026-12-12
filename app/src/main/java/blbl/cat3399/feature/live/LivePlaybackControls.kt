package blbl.cat3399.feature.live

import blbl.cat3399.feature.player.PlaybackSleepTimer
import blbl.cat3399.feature.player.SleepOption

internal enum class LivePlaybackCommand { PLAY, PAUSE, TOGGLE }
internal enum class LivePlaybackAction { NONE, PAUSE, RESUME, RELOAD }

/** User intent survives temporary stops and source changes. A failed load is retryable with OK. */
internal class LivePlaybackControls {
    var wantsPlayback = true
        private set
    var audioOnly = false
        private set
    val timer = PlaybackSleepTimer()

    /** A null selection is pending. Commit only after the engine accepts the video track change. */
    fun changeAudioOnly(enabled: Boolean, audioSelected: Boolean?, disableVideo: (Boolean) -> Unit): Boolean {
        if (enabled && audioSelected == false) return false
        if (enabled != audioOnly) {
            disableVideo(enabled)
            audioOnly = enabled
        }
        return true
    }

    fun handle(
        command: LivePlaybackCommand,
        loading: Boolean,
        canResume: Boolean,
        playWhenReady: Boolean,
    ): LivePlaybackAction {
        val active = wantsPlayback && (loading || (canResume && playWhenReady))
        wantsPlayback = when (command) {
            LivePlaybackCommand.PLAY -> true
            LivePlaybackCommand.PAUSE -> false
            LivePlaybackCommand.TOGGLE -> !active
        }
        if (!wantsPlayback) return LivePlaybackAction.PAUSE
        timer.onResume()
        return when {
            active -> LivePlaybackAction.NONE
            canResume -> LivePlaybackAction.RESUME
            else -> LivePlaybackAction.RELOAD
        }
    }

    fun expireIfDue(nowMs: Long): Boolean {
        if (!timer.consumeIfDue(nowMs)) return false
        wantsPlayback = false
        return true
    }

    fun restore(play: Boolean, minutes: Int, deadlineMs: Long) {
        wantsPlayback = play
        val option = sleepOptions.firstOrNull { it.minutes == minutes } ?: SleepOption.OFF
        timer.set(option, deadlineMs - option.minutes * 60_000L)
    }

    companion object {
        val sleepOptions = SleepOption.entries.filter { it == SleepOption.OFF || it.minutes > 0 }
    }
}
