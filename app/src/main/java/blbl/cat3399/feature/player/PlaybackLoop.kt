package blbl.cat3399.feature.player

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.feature.player.engine.BlblPlayerEngine

/** Scoped to one PlaybackTimeline. A quality/subtitle reload keeps it, a new video gets a fresh one. */
internal class PlaybackLoop {
    var startMs: Long? = null
        private set
    var endMs: Long? = null
        private set
    val active get() = endMs != null
    private var lastJumpAtMs: Long? = null

    fun markStart(positionMs: Long, durationMs: Long): Boolean {
        if (positionMs !in 0L..durationMs || durationMs - positionMs < MIN_LENGTH_MS) return false
        startMs = positionMs
        clearEnd()
        return true
    }

    fun markEnd(positionMs: Long, durationMs: Long): Boolean {
        val start = startMs ?: return false
        if (positionMs !in start..durationMs || positionMs - start < MIN_LENGTH_MS) return false
        endMs = positionMs
        lastJumpAtMs = null
        return true
    }

    fun clearEnd() {
        endMs = null
        lastJumpAtMs = null
    }

    fun restore(range: SavedLoop, durationMs: Long): Boolean {
        if (!range.validFor(durationMs)) return false
        startMs = range.startMs
        endMs = range.endMs
        lastJumpAtMs = null
        return true
    }

    fun clear() {
        startMs = null
        clearEnd()
    }

    fun onTimerChanged(timer: PlaybackSleepTimer): Boolean {
        if (!timer.overridesRepeat || startMs == null) return false
        clear()
        return true
    }

    fun onSeekSettled(positionMs: Long) {
        val end = endMs ?: return
        if (positionMs < end) lastJumpAtMs = null
    }

    fun status(): String {
        val start = startMs ?: return "设置 A 点"
        val end = endMs ?: return "A ${formatHms(start)} · 待设 B 点"
        return "${formatHms(start)} – ${formatHms(end)}"
    }

    fun marks(durationMs: Long): FloatArray {
        val start = startMs?.takeIf { it < durationMs } ?: return FloatArray(0)
        val a = start.toFloat() / durationMs
        val end = endMs ?: return floatArrayOf(a)
        return floatArrayOf(a, end.coerceAtMost(durationMs).toFloat() / durationMs)
    }

    /** Evaluate only the final user seek, never the transient positions of a drag or a stream reload. */
    fun leavesRange(targetMs: Long): Boolean {
        val start = startMs ?: return false
        val end = endMs ?: return false
        return targetMs !in start until end
    }

    fun jumpTarget(
        positionMs: Long,
        nowMs: Long,
        playing: Boolean,
        scrubbing: Boolean,
        ended: Boolean,
    ): Long? {
        val end = endMs ?: return null
        if (!playing || scrubbing) return null
        if (!ended && positionMs < end) {
            lastJumpAtMs = null
            return null
        }
        // An asynchronous seek can briefly leave the engine at B (or in STATE_ENDED).
        if (lastJumpAtMs?.let { nowMs - it < 500L } == true) return null
        lastJumpAtMs = nowMs
        return startMs
    }

    /** Wake close to B at the current speed without increasing the normal progress polling rate. */
    fun nextTickMs(positionMs: Long, speed: Float): Long {
        val end = endMs ?: return TICK_MS
        if (positionMs >= end || speed <= 0f || !speed.isFinite()) return TICK_MS
        return ((end - positionMs) / speed.toDouble()).toLong().coerceIn(16L, TICK_MS)
    }

    companion object {
        const val TICK_MS = 250L
        const val MIN_LENGTH_MS = 1_000L
    }
}

internal enum class LoopAction { START, END, CHANGE_END, CLEAR }

internal fun PlayerActivity.applyLoopAction(action: LoopAction, positionMs: Long, durationMs: Long) {
    val engine = player ?: return
    val loop = timeline.loop
    if (action != LoopAction.CLEAR && sleepTimer.overridesRepeat) {
        AppToast.show(this, "请先取消按集定时暂停，再设置 A-B 循环")
        return
    }
    when (action) {
        LoopAction.START -> if (!loop.markStart(positionMs, durationMs)) {
            AppToast.show(this, "A 点与片尾至少要相隔 1 秒")
            return
        }
        LoopAction.END -> if (!loop.markEnd(positionMs, durationMs)) {
            AppToast.show(this, "B 点须在 A 点之后至少 1 秒")
            return
        }
        LoopAction.CHANGE_END -> loop.clearEnd()
        LoopAction.CLEAR -> loop.clear()
    }
    cancelPendingAutoResume(reason = "user_seek")
    cancelPendingAutoSkip(reason = "ab_loop", markIgnored = false)
    syncPlaybackLoop(engine)
    if (action == LoopAction.END) engine.seekTo(requireNotNull(loop.startMs))
    hideSettingsPanel()
    val message = when (action) {
        LoopAction.START -> "已标记 A 点 ${formatHms(positionMs)}，请在终点设置 B 点"
        LoopAction.END -> "A-B 循环  ${loop.status()}，移出范围可退出"
        LoopAction.CHANGE_END -> "已保留 A 点，请重新设置 B 点"
        LoopAction.CLEAR -> "已清除 A-B 标记"
    }
    showSeekHint(message, hold = false)
}

internal fun PlayerActivity.syncPlaybackLoop(engine: BlblPlayerEngine) {
    applyPlaybackMode(engine)
    timeline.draw(this)
    (binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { refreshSettings(it) }
}

internal fun PlayerActivity.clearPlaybackLoop(showMessage: Boolean = false) {
    if (timeline.loop.startMs == null) return
    timeline.loop.clear()
    player?.let { syncPlaybackLoop(it) }
    if (showMessage) AppToast.show(this, "已移出 A-B 范围，循环已关闭")
}

internal fun PlayerActivity.commitUserSeek(engine: BlblPlayerEngine, targetMs: Long) {
    if (timeline.loop.leavesRange(targetMs)) clearPlaybackLoop(showMessage = true)
    engine.seekTo(targetMs)
}

/** Also called directly on STATE_ENDED so an endpoint at the last frame takes priority over auto-next. */
internal fun PlayerActivity.advancePlaybackLoop(): Long {
    val loop = timeline.loop
    if (!loop.active || initialSourcePending || isFinishing || isDestroyed ||
        !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || pauseForSleepTimerIfDue()
    ) return PlaybackLoop.TICK_MS
    val engine = player ?: return PlaybackLoop.TICK_MS
    val ended = engine.playbackState == Player.STATE_ENDED
    val position = engine.currentPosition
    val playing = engine.playWhenReady && (ended || engine.isPlaying)
    val dragging = scrubbing || holdScrubPreviewPosMs != null || keySeekPreviewPosMs != null
    val target = loop.jumpTarget(position, SystemClock.elapsedRealtime(), playing, dragging, ended)
    if (target != null) {
        engine.seekTo(target)
        if (ended && engine.playWhenReady) engine.play()
    }
    return if (playing && !dragging) loop.nextTickMs(target ?: position, engine.playbackSpeed) else PlaybackLoop.TICK_MS
}
