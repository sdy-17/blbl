package blbl.cat3399.feature.player

import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.core.prefs.AppPrefs
import blbl.cat3399.core.ui.AppToast
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class SleepOption(val label: String, val minutes: Int = 0) {
    OFF("取消定时"),
    CURRENT("本集播完暂停"),
    NEXT("再看一集后暂停"),
    MIN_15("15 分钟后暂停", 15),
    MIN_30("30 分钟后暂停", 30),
    MIN_60("60 分钟后暂停", 60),
    MIN_90("90 分钟后暂停", 90),
}

/** A single player session uses elapsed realtime, independent of seeks, speed and wall clock changes. */
internal class PlaybackSleepTimer {
    var option = SleepOption.OFF
        private set
    var paused = false
        private set
    var deadlineMs = 0L
        private set
    var pauseCount = 0L
        private set

    val overridesRepeat get() = option == SleepOption.CURRENT || option == SleepOption.NEXT
    val blocksNext get() = paused || option == SleepOption.CURRENT

    fun set(value: SleepOption, nowMs: Long) {
        option = value
        paused = false
        deadlineMs = if (value.minutes > 0) nowMs + value.minutes * 60_000L else 0L
    }

    fun remainingMs(nowMs: Long) = (deadlineMs - nowMs).coerceAtLeast(0L)

    fun status(nowMs: Long): String = when {
        option == SleepOption.OFF -> "关"
        option.minutes == 0 -> option.label
        else -> "剩余 ${(remainingMs(nowMs) + 59_999L) / 60_000L} 分钟"
    }

    fun onNewMedia() {
        paused = false
        if (option == SleepOption.NEXT) option = SleepOption.CURRENT
    }

    fun startMedia(restored: PlaybackSessionState?) {
        if (restored == null) {
            onNewMedia()
            return
        }
        // Recreating the engine consumes neither a new episode nor a fresh minute interval.
        option = restored.option
        deadlineMs = if (option.minutes > 0) restored.deadlineMs else 0L
        paused = option == SleepOption.OFF && restored.timerPaused
    }

    fun onResume() {
        paused = false
    }

    /** The episode budget only changes when the player actually switches media, never on a preview. */
    fun consumeIfDue(nowMs: Long, ended: Boolean = false, hasNext: Boolean = true): Boolean {
        val due = when (option) {
            SleepOption.OFF -> false
            SleepOption.CURRENT -> ended
            SleepOption.NEXT -> ended && !hasNext
            else -> nowMs >= deadlineMs
        }
        if (due) {
            set(SleepOption.OFF, nowMs)
            paused = true
            pauseCount++
        }
        return due
    }
}

internal fun PlayerActivity.configureSleepTimer(value: SleepOption) {
    sleepTimer.set(value, SystemClock.elapsedRealtime())
    val clearLoop = timeline.loop.onTimerChanged(sleepTimer)
    if (clearLoop) timeline.draw(this)
    player?.let { applyPlaybackMode(it) }
    refreshSleepTimerStatus()
    AppToast.show(this, when {
        clearLoop -> "已清除 A-B 标记，${value.label}"
        value == SleepOption.OFF -> "已取消定时暂停"
        else -> value.label
    })
    scheduleSleepTimer()
}

internal fun PlayerActivity.scheduleSleepTimer() {
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    if (sleepTimer.option.minutes > 0) {
        sleepTimerJob = lifecycleScope.launch {
            while (isActive && !isFinishing && !isDestroyed) {
                val remaining = sleepTimer.remainingMs(SystemClock.elapsedRealtime())
                if (remaining == 0L) {
                    pauseForSleepTimerIfDue()
                    break
                }
                delay(minOf(remaining, 60_000L))
                if (isSettingsPanelVisible()) refreshSleepTimerStatus()
            }
        }
    }
}

private fun PlayerActivity.refreshSleepTimerStatus() {
    if (settingsPanelMenu != PlayerSettingsMenu.ROOT) return
    (binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { refreshSettings(it) }
}

internal fun PlayerActivity.cancelSleepTimerOnExit() {
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    sleepTimer.set(SleepOption.OFF, 0L)
}

internal fun PlayerActivity.pauseForSleepTimerIfDue(ended: Boolean = false, hasNext: Boolean = true): Boolean {
    if (sleepTimer.paused) return true
    if (!sleepTimer.consumeIfDue(SystemClock.elapsedRealtime(), ended, hasNext)) return false
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    clearAutoNextState("sleep_timer", resetUserCancellation = true)
    cancelPendingAutoSkip(reason = "sleep_timer", markIgnored = false)
    cancelHeldPlaybackInput()
    sponsorSubmitPanelState.wasPlayingBeforeOpen = false
    if (initialSourcePending) pendingPlayWhenReady = false
    player?.pause()
    updatePlayPauseIcon()
    if (!ended) requestReportProgressOnce("sleep_timer")
    refreshSleepTimerStatus()
    val message = if (!hasNext) "没有下一集，已暂停" else "定时结束，已暂停播放"
    AppToast.show(this, message)
    return true
}

/** Never follow a recommendation when the user has requested just one more episode. */
internal fun PlayerActivity.autoPlaybackMode(): String {
    if (timeline.loop.active || sleepTimer.blocksNext) return AppPrefs.PLAYER_PLAYBACK_MODE_NONE
    if (sleepTimer.option != SleepOption.NEXT) return resolvedPlaybackMode()
    val hasParts = partsListIndex in partsListItems.indices &&
        (partsListIndex < partsListItems.lastIndex || hasMorePlaylistItems(PlayerVideoListKind.PARTS))
    val hasPage = pageListIndex in pageListItems.indices && pageListIndex == playingIndexIn(pageListItems) &&
        (pageListIndex < pageListItems.lastIndex || hasMorePlaylistItems(PlayerVideoListKind.PAGE))
    return when {
        hasParts -> AppPrefs.PLAYER_PLAYBACK_MODE_PARTS_LIST
        hasPage -> AppPrefs.PLAYER_PLAYBACK_MODE_PAGE_LIST
        else -> AppPrefs.PLAYER_PLAYBACK_MODE_NONE
    }
}

internal fun PlayerActivity.playOneMoreForSleepTimer() {
    val kind = when (autoPlaybackMode()) {
        AppPrefs.PLAYER_PLAYBACK_MODE_PARTS_LIST -> PlayerVideoListKind.PARTS
        AppPrefs.PLAYER_PLAYBACK_MODE_PAGE_LIST -> PlayerVideoListKind.PAGE
        else -> {
            pauseForSleepTimerIfDue(ended = true, hasNext = false)
            return
        }
    }
    val next = (if (kind == PlayerVideoListKind.PARTS) partsListIndex else pageListIndex) + 1
    ensurePlaylistIndexLoaded(kind, next) { available ->
        if (sleepTimer.option != SleepOption.NEXT || !canApplyNextPlaybackResult(userInitiated = false)) {
            return@ensurePlaylistIndexLoaded
        }
        val items = if (kind == PlayerVideoListKind.PARTS) partsListItems else pageListItems
        val item = items.getOrNull(next)
        if (!available || item == null || (item.bvid.isBlank() && (item.aid ?: 0L) <= 0L)) {
            pauseForSleepTimerIfDue(ended = true, hasNext = false)
        } else if (kind == PlayerVideoListKind.PARTS) {
            playPartsListIndex(next)
        } else {
            playPageListIndex(next)
        }
    }
}
