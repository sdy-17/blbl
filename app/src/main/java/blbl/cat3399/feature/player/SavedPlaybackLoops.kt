package blbl.cat3399.feature.player

import android.content.Context
import android.text.InputType
import androidx.media3.common.Player
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class SavedLoop(val startMs: Long, val endMs: Long, val name: String = "") {
    fun validFor(durationMs: Long) = startMs >= 0 && endMs > startMs && endMs <= durationMs &&
        endMs - startMs >= PlaybackLoop.MIN_LENGTH_MS

    fun sameRange(other: SavedLoop) = startMs == other.startMs && endMs == other.endMs

    fun label(): String {
        val times = "${formatHms(startMs)} – ${formatHms(endMs)}"
        return if (name.isBlank()) times else "$times  ·  $name"
    }
}

internal object SavedLoops {
    const val LIMIT = 20
    fun key(owner: String, cid: Long) = "loops:$owner:$cid"

    fun read(raw: String?): List<SavedLoop> {
        if (raw.isNullOrBlank()) return emptyList()
        val data = try { JSONArray(raw) } catch (_: JSONException) { return emptyList() }
        val result = mutableListOf<SavedLoop>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val range = SavedLoop(
                item.optLong("a", -1), item.optLong("b", -1),
                BookmarkStore.shortNote(item.optString("name", "")),
            )
            if (range.validFor(Long.MAX_VALUE) && result.none { it.sameRange(range) }) result.add(range)
            if (result.size == LIMIT) break
        }
        return result
    }

    fun encode(items: List<SavedLoop>): String {
        val data = JSONArray()
        items.forEach {
            data.put(JSONObject().put("a", it.startMs).put("b", it.endMs).put("name", BookmarkStore.shortNote(it.name)))
        }
        return data.toString()
    }

    fun put(items: List<SavedLoop>, range: SavedLoop): List<SavedLoop>? {
        if (!range.validFor(Long.MAX_VALUE)) return null
        val rest = items.filterNot { it.sameRange(range) }
        if (rest.size >= LIMIT) return null
        return (rest + range).sortedWith(compareBy(SavedLoop::startMs, SavedLoop::endMs))
    }
}

/** One menu session. A late click must never write to a different video or profile. */
internal class SavedLoopMenu(private val host: PlayerActivity) {
    private val timeline = host.timeline
    private val engine = host.player
    private val owner = BiliClient.profileKey()
    private val cid = host.currentCid
    private val prefs = host.getSharedPreferences("blbl_playback_points", Context.MODE_PRIVATE)
    private val key = SavedLoops.key(owner, cid)
    private fun valid() = !host.isFinishing && !host.isDestroyed && host.timeline === timeline &&
        engine != null && host.player === engine && cid > 0 && host.currentCid == cid &&
        !host.initialSourcePending && owner == BiliClient.profileKey()

    private fun duration() = engine?.duration?.takeIf { it > 0 } ?: host.currentViewDurationMs ?: 0L

    private fun items() = SavedLoops.read(prefs.getString(key, null))

    private fun write(list: List<SavedLoop>) {
        val editor = prefs.edit()
        if (list.isEmpty()) editor.remove(key) else editor.putString(key, SavedLoops.encode(list))
        editor.apply()
    }

    fun addActions(actions: MutableList<Pair<String, () -> Unit>>) {
        val all = items()
        val start = timeline.loop.startMs
        val end = timeline.loop.endMs
        if (start != null && end != null) {
            val range = SavedLoop(start, end)
            val existing = all.firstOrNull { it.sameRange(range) }
            if (existing == null) {
                actions.add("保存当前片段到本机" to { if (valid()) edit(range, create = true) })
            } else {
                actions.add("修改当前片段名称" to { if (valid()) edit(existing, create = false) })
            }
        }
        if (all.isNotEmpty()) actions.add("已存片段　${all.size}/${SavedLoops.LIMIT}" to { if (valid()) browse(0) })
    }

    private fun edit(range: SavedLoop, create: Boolean) {
        if (create && items().size >= SavedLoops.LIMIT) {
            AppToast.show(host, "每个分 P 最多保存 ${SavedLoops.LIMIT} 个片段，请先删除旧片段")
            return
        }
        AppPopup.input(
            host, if (create) "保存片段 · ${range.label()}" else "修改片段名称",
            initial = range.name, hint = "名称可留空，最多 ${BookmarkStore.NOTE_LIMIT} 字",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            validate = {
                val fits = BookmarkStore.shortNote(it) == BookmarkStore.clean(it)
                if (!fits) AppToast.show(host, "名称不能超过 ${BookmarkStore.NOTE_LIMIT} 字")
                fits
            },
            onPositive = { name ->
                if (!valid()) return@input
                val current = items()
                if (!create && range !in current) return@input
                if (create && !range.validFor(duration())) {
                    AppToast.show(host, "片段超出当前视频时长")
                    return@input
                }
                val next = SavedLoops.put(current, range.copy(name = BookmarkStore.shortNote(name))) ?: return@input
                write(next)
                AppToast.show(host, if (create) "片段已保存到本机" else "片段名称已更新")
            },
        )
    }

    private fun browse(focus: Int) {
        val all = items()
        if (all.isEmpty()) return
        AppPopup.singleChoice(host, "本机片段 · ${all.size}/${SavedLoops.LIMIT}",
            all.map { it.label() }, focus.coerceIn(all.indices)) { i, _ ->
            if (!valid()) return@singleChoice
            val range = all.getOrNull(i) ?: return@singleChoice
            var picked = false
            AppPopup.singleChoice(host, range.label(), listOf("从 A 点开始循环", "修改名称", "删除片段"), 0,
                onDismiss = { if (!picked && valid()) browse(i) },
            ) choice@{ action, _ ->
                if (!valid()) return@choice
                picked = true
                when (action) {
                    0 -> restore(range)
                    1 -> edit(range, create = false)
                    2 -> AppPopup.confirm(
                        host, "删除本机片段", "确定删除「${range.label()}」？正在播放的循环会保留。",
                        positiveText = "删除", preferCancel = true,
                        onPositive = { if (valid()) write(items() - range) },
                        onDismiss = { if (valid()) browse(i) },
                    )
                }
            }
        }
    }

    private fun restore(range: SavedLoop) {
        val player = engine ?: return
        if (host.sleepTimer.overridesRepeat) {
            AppToast.show(host, "请先取消按集定时暂停，再设置 A-B 循环")
            return
        }
        if (player.playbackState == Player.STATE_IDLE || !timeline.loop.restore(range, duration())) {
            AppToast.show(host, "片段超出当前视频时长或播放尚未就绪")
            return
        }
        host.syncPlaybackLoop(player)
        host.seekToNamedPoint(range.startMs, "A-B 循环  " + range.label())
    }
}
