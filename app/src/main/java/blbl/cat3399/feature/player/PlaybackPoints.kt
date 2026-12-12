package blbl.cat3399.feature.player

import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.core.image.makeQr
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupAction
import blbl.cat3399.core.ui.popup.PopupActionRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object PlaybackPoints {
    const val LIMIT = 50
    private val bvidPattern = Regex("BV[a-zA-Z0-9]{10}")

    fun key(profile: String, cid: Long) = "points:$profile:$cid"

    fun read(raw: String?, durationMs: Long?): List<Long> = raw.orEmpty().split(',')
        .mapNotNull(String::toLongOrNull)
        .filter { it >= 0 && (durationMs == null || durationMs <= 0 || it < durationMs) }
        .distinct().sorted().take(LIMIT)

    fun shareUrl(bvid: String, epId: Long?, page: Int?, positionMs: Long): String? {
        val time = positionMs.coerceAtLeast(0L) / 1000
        if (epId != null && epId > 0) return "https://www.bilibili.com/bangumi/play/ep$epId?t=$time"
        if (!bvidPattern.matches(bvid) || page == null || page <= 0) return null
        return "https://www.bilibili.com/video/$bvid?p=$page&t=$time"
    }
}

internal fun PlayerActivity.showTimeBookmarks() {
    val engine = player ?: return
    val cid = currentCid
    val snapshot = timeline
    if (initialSourcePending || cid <= 0) return
    val profile = BiliClient.profileKey()
    val bookmarks = BookmarkStore(this, profile, cid)
    fun duration() = engine.duration.takeIf { it > 0 } ?: currentViewDurationMs
    val all = bookmarks.points()
    val now = engine.currentPosition.coerceAtLeast(0L) / 1000 * 1000
    fun valid() = snapshot === timeline && engine === player && currentCid == cid && !initialSourcePending &&
        profile == BiliClient.profileKey() && !isFinishing && !isDestroyed

    fun label(time: Long): String {
        val note = bookmarks.note(time).ifEmpty {
            val index = ChapterNavigation.indexAt(snapshot.chapters, time)
            snapshot.chapters.getOrNull(index)?.title?.take(28).orEmpty()
        }
        return listOfNotNull(formatHms(time), note.takeIf { it.isNotEmpty() }).joinToString("  ·  ")
    }

    fun editNote(time: Long) {
        AppPopup.input(
            this, "书签备注 · " + formatHms(time), initial = bookmarks.note(time),
            hint = "最多 ${BookmarkStore.NOTE_LIMIT} 字，留空移除备注",
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            validate = { text ->
                val ok = BookmarkStore.shortNote(text) == BookmarkStore.clean(text)
                if (!ok) AppToast.show(this, "备注不能超过 ${BookmarkStore.NOTE_LIMIT} 字")
                ok
            },
            onPositive = { text ->
                if (valid() && bookmarks.updateNote(time, text)) {
                    AppToast.show(this, if (BookmarkStore.clean(text).isEmpty()) "已移除备注" else "已保存备注")
                }
            },
        )
    }

    fun confirmDelete(time: Long) {
        AppPopup.confirm(
            this, "删除时间书签", "确定删除「${label(time)}」及其备注？",
            positiveText = "删除", preferCancel = true,
            onPositive = {
                if (valid()) {
                    bookmarks.delete(time)
                    AppToast.show(this, "已删除书签 " + formatHms(time))
                }
            },
        )
    }

    val actions = buildList<Pair<String, () -> Unit>> {
        add("保存当前位置　" + formatHms(now) to {
            AppToast.show(this@showTimeBookmarks, bookmarks.save(now, duration()))
        })
        if (all.isNotEmpty()) {
            add("编辑备注或删除书签…" to {
                AppPopup.singleChoice(this@showTimeBookmarks, "选择要编辑的书签", all.map(::label), 0) { i, _ ->
                    val time = all[i]
                    if (valid()) {
                        AppPopup.singleChoice(this@showTimeBookmarks, label(time), listOf("编辑备注", "删除书签"), 0) { action, _ ->
                            if (valid()) {
                                if (action == 0) editNote(time) else confirmDelete(time)
                            }
                        }
                    }
                }
                Unit
            })
        }
        val visibleEnd = duration()?.takeIf { it > 0L } ?: Long.MAX_VALUE
        for (time in all) {
            if (time >= visibleEnd) break
            add(label(time) to {
                val end = duration()
                if (end != null && end > 0 && time >= end) {
                    AppToast.show(this@showTimeBookmarks, "书签超出视频时长")
                } else {
                    seekToNamedPoint(time, "书签 " + formatHms(time))
                }
            })
        }
    }
    AppPopup.singleChoice(this, "时间书签 · ${all.size}/${PlaybackPoints.LIMIT}", actions.map { it.first }, 0) { index, _ ->
        if (valid()) actions.getOrNull(index)?.second?.invoke()
    }
}

internal fun PlayerActivity.seekToNamedPoint(timeMs: Long, label: String) {
    val engine = player ?: return
    cancelPendingAutoResume(reason = "user_seek")
    cancelPendingAutoSkip(reason = "user_seek", markIgnored = true)
    cancelPendingAutoNext(reason = "user_seek", markCancelledByUser = false)
    commitUserSeek(engine, timeMs)
    requestDanmakuSegmentsForPosition(timeMs, immediate = true)
    hideSettingsPanel()
    showSeekHint(label.take(28), hold = false)
}

internal fun PlayerActivity.showProgressQr() {
    val engine = player ?: return
    val snapshot = timeline
    val position = engine.currentPosition.coerceAtLeast(0L)
    val page = currentVideoDetail?.pages?.firstOrNull { it.cid == currentCid }?.page
    val url = PlaybackPoints.shareUrl(currentBvid, currentEpId, page, position)
    if (initialSourcePending || url == null) {
        AppToast.show(this, "暂时无法获取当前分 P 链接")
        return
    }
    lifecycleScope.launch {
        val bitmap = try {
            withContext(Dispatchers.Default) { makeQr(url, 480, margin = 4) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AppToast.show(this@showProgressQr, "二维码生成失败")
            return@launch
        }
        if (timeline !== snapshot || player !== engine || !isSettingsPanelVisible() ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
        AppPopup.custom(
            context = this@showProgressQr,
            title = "手机扫码打开视频 · " + formatHms(position),
            actions = listOf(PopupAction(PopupActionRole.POSITIVE, "关闭")),
        ) { context ->
            ImageView(context).apply {
                adjustViewBounds = true
                maxHeight = (resources.displayMetrics.heightPixels * 0.45f).toInt()
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "带当前播放时间的视频链接二维码"
                setImageBitmap(bitmap)
            }
        }
    }
}
