package blbl.cat3399.feature.player

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.doOnNextLayout
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.hideImeReliable
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.core.ui.showImeReliable
import blbl.cat3399.core.ui.userScaledContext
import blbl.cat3399.databinding.ItemPopupChoiceBinding
import blbl.cat3399.databinding.ViewSubtitleBrowserBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SubtitleBrowser {
    var repository = SubtitleRepository()
        private set
    private var dialog: SubtitleDialog? = null

    fun show(activity: PlayerActivity, danmaku: Boolean = false, restoreFocus: () -> Boolean) {
        if (activity.initialSourcePending || activity.player == null || !danmaku && activity.currentVideoDetail == null ||
            activity.currentCid <= 0L
        ) {
            AppToast.show(activity, if (danmaku) "弹幕信息暂不可用" else "字幕信息暂不可用")
            return
        }
        if (dialog != null) return
        val panel = SubtitleDialog(activity, danmaku)
        dialog = panel
        panel.show(restoreFocus) { if (dialog === panel) dialog = null }
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
        // Called by the player at media boundaries. Release signed URLs and the previous hot track.
        repository = SubtitleRepository()
    }
}

private class SubtitleDialog(private val activity: PlayerActivity, private val danmaku: Boolean) {
    private val request = activity.subtitleRequest()
    private val label = if (danmaku) "弹幕" else "字幕"
    private var transcript: DanmakuTranscript? = null
    private var generation = activity.danmakuLoadGeneration
    private var rules = activity.session.danmaku.localRules
    private val binding = ViewSubtitleBrowserBinding.inflate(LayoutInflater.from(activity.userScaledContext()))
    private val query = binding.subtitleQuery
    private val list = binding.subtitleResults
    private val layout = LinearLayoutManager(list.context)
    private lateinit var popup: PopupHandle
    private var loading: Job? = null
    private var filtering: Job? = null
    private var track: SubtitleItem? = null
    private var cues: List<SubtitleCue> = emptyList()
    private val count get() = transcript?.size ?: cues.size
    private var closed = false

    fun show(restoreFocus: () -> Boolean, onClosed: () -> Unit) {
        list.layoutManager = layout
        list.itemAnimator = null
        if (danmaku) {
            query.setHint(R.string.vod_dm_find_hint)
            binding.danmakuLikedOnly.setOnCheckedChangeListener { _, _ -> render(focusRows = false) }
        }
        binding.subtitleClose.setOnClickListener { dismiss() }
        binding.subtitleClear.setOnClickListener {
            if (count == 0 || danmaku && query.length() == 0) {
                load()
            } else {
                query.text.clear()
                render(focusRows = true)
            }
        }
        query.doAfterTextChanged {
            if (danmaku) updateClearButton()
            if (query.hasFocus()) render(focusRows = false)
        }
        query.setOnClickListener { query.showImeReliable { active() && query.hasFocus() } }
        query.setOnEditorActionListener { _, action, event ->
            if (action != EditorInfo.IME_ACTION_SEARCH && event?.keyCode != KeyEvent.KEYCODE_ENTER) {
                return@setOnEditorActionListener false
            }
            if (event == null || event.action == KeyEvent.ACTION_DOWN) render(focusRows = true)
            true
        }
        query.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_DPAD_DOWN || count == 0) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) render(focusRows = true)
            true
        }
        popup = PopupHost.from(activity).showModal(
            title = null,
            contentView = binding.root,
            actions = emptyList(),
            cancelable = true,
            onBackPressed = { dismiss(); true },
            onDismiss = {
                cancel()
                onClosed()
            },
            onRestoreFocus = { request.isCurrent(activity) && restoreFocus() },
        )
        load()
    }

    private fun updateClearButton() {
        binding.subtitleClear.setText(if (danmaku && query.length() == 0) R.string.vod_dm_refresh else R.string.search_clear)
    }

    private fun load() {
        if (loading?.isActive == true || closed || !popup.isShowing) return
        if (!request.isCurrent(activity)) return dismiss()
        filtering?.cancel()
        binding.subtitleClear.isEnabled = false
        binding.subtitleStatus.setText(if (danmaku) R.string.vod_dm_loading else R.string.subtitle_browser_loading)
        loading = activity.lifecycleScope.launch {
            if (danmaku) {
                loadDanmaku()
                return@launch
            }
            // An in-progress language switch or normal subtitle load owns its own job.
            activity.subtitleLoadJob?.join()
            val detail = activity.currentVideoDetail
            if (detail == null || !active()) return@launch dismiss()
            val prepared = activity.prepareSubtitleConfig(
                detail, request.media.bvid, request.media.cid, activity.currentAid, activity.trace, request,
            )
            if (!active()) return@launch dismiss()
            // Browsing makes languages discoverable without enabling an overlay or reloading video.
            if (prepared.items.isNotEmpty() && activity.subtitleItems != prepared.items) {
                activity.subtitleItems = prepared.items
                (activity.binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { activity.refreshSettings(it) }
            }
            track = selectSubtitle(prepared.items, request.language)
            cues = prepared.document?.cues.orEmpty()
            if (cues.isEmpty()) {
                if (prepared.retryable && !prepared.needsLogin) {
                    binding.subtitleClear.text = "重试"
                    binding.subtitleClear.isEnabled = true
                    binding.subtitleClear.requestFocus()
                }
                binding.subtitleStatus.text = when {
                    prepared.needsLogin -> "请登录后查看字幕"
                    prepared.retryable -> "字幕加载失败，请重试"
                    else -> "该视频暂无字幕"
                }
                return@launch
            }
            query.isEnabled = true
            updateClearButton()
            binding.subtitleClear.isEnabled = true
            render(focusRows = true)
        }
    }

    private suspend fun loadDanmaku() {
        generation = activity.danmakuLoadGeneration
        rules = activity.session.danmaku.localRules
        val segments = activity.danmakuSegmentItems.toSortedMap().values.toList()
        val duration = activity.player?.duration?.takeIf { it > 0 } ?: activity.currentViewDurationMs
        query.isEnabled = false
        binding.danmakuLikedOnly.isEnabled = false
        list.adapter = null
        transcript = withContext(Dispatchers.Default) { DanmakuTranscript.read(segments, rules, duration) }
        if (!active()) return dismiss()
        updateClearButton()
        binding.subtitleClear.isEnabled = true
        binding.danmakuLikedOnly.visibility = if (count > 0) View.VISIBLE else View.GONE
        if (count == 0) {
            binding.subtitleStatus.setText(if (activity.session.danmaku.enabled) R.string.vod_dm_empty else R.string.vod_dm_off)
            binding.subtitleClear.requestFocus()
            return
        }
        query.isEnabled = true
        binding.danmakuLikedOnly.isEnabled = true
        render(focusRows = true)
    }

    private fun active(): Boolean = !closed && popup.isShowing && request.isCurrent(activity) &&
        (!danmaku || generation == activity.danmakuLoadGeneration && rules == activity.session.danmaku.localRules)

    private fun canUseRow(): Boolean = active() && !activity.initialSourcePending &&
        (danmaku || selectSubtitle(activity.subtitleItems, request.language) == track)

    private fun render(focusRows: Boolean) {
        if (count == 0 || !query.isEnabled) return
        if (!active()) return dismiss()
        filtering?.cancel()
        if (focusRows && query.hasFocus()) query.hideImeReliable()
        val term = query.text.toString().trim()
        val likedOnly = binding.danmakuLikedOnly.isChecked
        val snapshot = transcript
        filtering = activity.lifecycleScope.launch {
            if (term.isNotEmpty() && !focusRows) delay(140)
            val results = if (snapshot == null && term.isEmpty()) cues else withContext(Dispatchers.Default) {
                snapshot?.search(term, likedOnly) ?: cues.searchSubtitles(term)
            }
            if (!active()) return@launch dismiss()
            fun currentFilter() = query.text.toString().trim() == term && likedOnly == binding.danmakuLikedOnly.isChecked
            if (!currentFilter()) return@launch
            val position = activity.player?.currentPosition ?: 0L
            val index = if (term.isBlank()) results.subtitleIndexAt(position) else 0
            val source = if (danmaku) "已加载弹幕" else track?.lanDoc.orEmpty()
            binding.subtitleStatus.text = when {
                results.isEmpty() && likedOnly -> activity.getString(R.string.vod_dm_no_like_match)
                results.isEmpty() -> "没有匹配的$label，试试其他关键词"
                else -> "$source  ·  ${results.size}/$count 条  ·  确认跳转，长按存书签，左键搜索"
            }
            val adapter = CueAdapter(results, term, position, ::focusSearch, bookmark = { cue ->
                if (currentFilter() && canUseRow()) activity.bookmarkTimedText(cue, label)
            }) { cue ->
                if (currentFilter()) jump(cue)
            }
            list.adapter = adapter
            if (results.isEmpty()) {
                if (focusRows) query.requestFocus()
                return@launch
            }
            layout.scrollToPositionWithOffset(index, 0)
            if (focusRows) list.doOnNextLayout {
                if (active() && list.adapter === adapter) layout.findViewByPosition(index)?.requestFocus()
            }
        }
    }

    private fun focusSearch() {
        query.requestFocus()
        query.setSelection(query.length())
    }

    private fun jump(cue: SubtitleCue) {
        if (!canUseRow()) {
            dismiss()
            return
        }
        val duration = activity.player?.duration ?: 0L
        if (duration > 0 && cue.startMs >= duration) {
            AppToast.show(activity, "此${label}超出视频时长")
            return
        }
        dismiss()
        activity.seekToNamedPoint(cue.startMs, "$label " + formatHms(cue.startMs))
    }

    private fun cancel() {
        if (closed) return
        closed = true
        loading?.cancel()
        filtering?.cancel()
        if (query.hasFocus()) query.hideImeReliable()
    }

    fun dismiss() {
        cancel()
        popup.dismiss()
    }
}

private class CueAdapter(
    private val cues: List<SubtitleCue>,
    private val term: String,
    private val positionMs: Long,
    private val search: () -> Unit,
    private val bookmark: (SubtitleCue) -> Unit,
    private val jump: (SubtitleCue) -> Unit,
) : RecyclerView.Adapter<CueAdapter.Row>() {
    class Row(val binding: ItemPopupChoiceBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemCount() = cues.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Row(ItemPopupChoiceBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Row, position: Int) {
        val cue = cues[position]
        val match = if (term.isEmpty()) -1 else cue.text.indexOf(term, ignoreCase = true)
        val offset = (match - 12).coerceAtLeast(0)
        val prefix = formatHms(cue.startMs) + if (offset > 0) "    …" else "    "
        val text = SpannableString(prefix + cue.text.substring(offset))
        if (match >= 0) {
            val start = prefix.length + match - offset
            text.setSpan(StyleSpan(Typeface.BOLD), start, start + term.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        holder.binding.tvLabel.text = text
        holder.binding.tvCheck.visibility = if (positionMs in cue.startMs until cue.endMs) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener { jump(cue) }
        holder.itemView.setOnLongClickListener {
            bookmark(cue)
            true
        }
        holder.itemView.setOnKeyListener { _, key, event ->
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || (position == 0 && key == KeyEvent.KEYCODE_DPAD_UP)) {
                if (event.action == KeyEvent.ACTION_DOWN) search()
                true
            } else {
                key == KeyEvent.KEYCODE_DPAD_DOWN && position == cues.lastIndex
            }
        }
    }
}
