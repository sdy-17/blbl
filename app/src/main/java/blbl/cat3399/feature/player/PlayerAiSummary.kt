package blbl.cat3399.feature.player

import androidx.lifecycle.lifecycleScope
import blbl.cat3399.core.api.BiliExtrasApi
import blbl.cat3399.core.api.VideoAiSummary
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AiSummaryJumpRow(
    val label: String,
    val timestampMs: Long?,
)

internal fun buildAiSummaryJumpRows(summary: VideoAiSummary): List<AiSummaryJumpRow> {
    val rows = ArrayList<AiSummaryJumpRow>()
    if (summary.summary.isNotBlank()) {
        rows.add(AiSummaryJumpRow(label = "【总览】${summary.summary}", timestampMs = null))
    }
    for (section in summary.sections) {
        val secTime = formatHms(section.timestampSec * 1000L)
        if (section.title.isNotBlank()) {
            rows.add(
                AiSummaryJumpRow(
                    label = "[$secTime] ${section.title}",
                    timestampMs = section.timestampSec * 1000L,
                ),
            )
        }
        for (point in section.points) {
            val ptTime = formatHms(point.timestampSec * 1000L)
            rows.add(
                AiSummaryJumpRow(
                    label = "  · [$ptTime] ${point.content}",
                    timestampMs = point.timestampSec * 1000L,
                ),
            )
        }
    }
    return rows
}

internal fun PlayerActivity.showAiSummaryDialog() {
    val bvid = currentBvid.trim()
    val cid = currentCid
    if (bvid.isBlank() || cid <= 0L) {
        AppToast.show(this, "当前视频暂不支持 AI 总结")
        return
    }
    val upMid = currentUpMid.takeIf { it > 0L }
    AppToast.show(this, "正在获取 AI 视频总结…")
    val token = autoResumeToken
    lifecycleScope.launch {
        val summary =
            try {
                withContext(Dispatchers.IO) {
                    BiliExtrasApi.videoAiSummary(bvid = bvid, cid = cid, upMid = upMid)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) return@launch
                AppToast.show(this@showAiSummaryDialog, "获取 AI 总结失败")
                return@launch
            }
        if (token != autoResumeToken || isFinishing || isDestroyed) return@launch
        if (summary == null || summary.isEmpty()) {
            AppToast.show(this@showAiSummaryDialog, "该视频暂无 AI 总结")
            return@launch
        }
        val rows = buildAiSummaryJumpRows(summary)
        if (rows.isEmpty()) {
            AppToast.show(this@showAiSummaryDialog, "该视频暂无 AI 总结")
            return@launch
        }
        AppPopup.singleChoice(
            context = this@showAiSummaryDialog,
            title = "AI 视频总结 · 选中可空降",
            items = rows.map { it.label },
            checkedIndex = 0,
        ) { which, _ ->
            val picked = rows.getOrNull(which) ?: return@singleChoice
            val targetMs = picked.timestampMs
            val exo = player
            if (targetMs != null && exo != null) {
                hideSettingsPanel()
                commitUserSeek(exo, targetMs)
                requestDanmakuSegmentsForPosition(targetMs, immediate = true)
                showSeekHint("已空降至 ${formatHms(targetMs)}", hold = false)
            }
        }
    }
}
