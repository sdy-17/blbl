package blbl.cat3399.feature.player

import androidx.media3.common.Player
import blbl.cat3399.core.api.video.VideoChapter
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.prefs.PlaybackTool
import blbl.cat3399.core.prefs.PlayerCustomShortcutAction
import blbl.cat3399.core.ui.AppToast

internal fun supportsVodShortcut(action: PlayerCustomShortcutAction): Boolean =
    action !is PlayerCustomShortcutAction.Tool || !action.tool.liveOnly

internal fun relativeSeekTarget(positionMs: Long, seconds: Int, durationMs: Long): Long? {
    if (durationMs <= 0L || seconds !in PlayerCustomShortcutAction.seekSteps) return null
    val start = positionMs.coerceIn(0L, durationMs)
    val delta = seconds * 1000L
    return if (delta > 0 && durationMs - start <= delta) durationMs - 1L else (start + delta).coerceAtLeast(0L)
}

internal fun adjacentChapter(chapters: List<VideoChapter>, positionMs: Long, next: Boolean): VideoChapter? {
    val current = ChapterNavigation.indexAt(chapters, positionMs)
    return chapters.getOrNull(if (next) current + 1 else current - 1)
}

private fun PlayerActivity.canNavigateFromShortcut(): Boolean {
    val engine = player
    if (engine == null || initialSourcePending || currentCid <= 0 || engine.playbackState == Player.STATE_IDLE) {
        AppToast.show(this, "正在加载视频，请稍后再试")
        return false
    }
    return !scrubbing && holdSeekJob == null && keySeekPreviewPosMs == null
}

internal fun PlayerActivity.seekFromShortcut(seconds: Int) {
    if (!canNavigateFromShortcut()) return
    val engine = player ?: return
    val duration = engine.duration.takeIf { it > 0L } ?: currentViewDurationMs ?: 0L
    val target = relativeSeekTarget(engine.currentPosition, seconds, duration)
    if (target == null) {
        AppToast.show(this, "暂时无法取得视频时长")
        return
    }
    seekToNamedPoint(target, formatHms(target))
}

internal fun PlayerActivity.runPlaybackTool(tool: PlaybackTool) {
    if (tool == PlaybackTool.TIMER) return showSleepTimerDialog()
    if (!canNavigateFromShortcut()) return
    val engine = player ?: return
    when (tool) {
        PlaybackTool.JUMP -> showTimeJump()
        PlaybackTool.BOOKMARK -> {
            val duration = engine.duration.takeIf { it > 0L } ?: currentViewDurationMs
            val time = engine.currentPosition.coerceAtLeast(0L) / 1000 * 1000
            val bookmarks = BookmarkStore(this, BiliClient.profileKey(), currentCid)
            AppToast.show(this, bookmarks.save(time, duration))
        }
        PlaybackTool.BOOKMARKS -> showTimeBookmarks()
        PlaybackTool.SUBTITLES -> subtitleBrowser.show(this) { false }
        PlaybackTool.DANMAKU -> subtitleBrowser.show(this, danmaku = true) { false }
        PlaybackTool.LOOP -> showPlaybackLoopDialog()
        PlaybackTool.CHAPTERS, PlaybackTool.PREVIOUS_CHAPTER, PlaybackTool.NEXT_CHAPTER -> {
            val chapters = timeline.chapters
            if (chapters.isEmpty()) {
                AppToast.show(this, "当前视频暂无章节")
                return
            }
            if (tool == PlaybackTool.CHAPTERS) return showChaptersDialog()
            val next = tool == PlaybackTool.NEXT_CHAPTER
            val chapter = adjacentChapter(chapters, engine.currentPosition, next)
            if (chapter == null) {
                AppToast.show(this, if (next) "没有下一章" else "没有上一章")
            } else {
                seekToNamedPoint(chapter.startMs, chapter.title)
            }
        }
        PlaybackTool.TIMER, PlaybackTool.LIVE_ROOMS, PlaybackTool.LIVE_AUDIO, PlaybackTool.LIVE_RECONNECT -> Unit
    }
}
