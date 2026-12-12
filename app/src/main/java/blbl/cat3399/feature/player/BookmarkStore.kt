package blbl.cat3399.feature.player

import android.content.Context
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast

/** Keep the existing timestamp list readable by older previews. An optional note belongs to one point. */
internal class BookmarkStore(context: Context, profile: String, cid: Long) {
    private val prefs = context.getSharedPreferences("blbl_playback_points", Context.MODE_PRIVATE)
    private val key = PlaybackPoints.key(profile, cid)

    fun points(durationMs: Long? = null) = PlaybackPoints.read(prefs.getString(key, null), durationMs)

    fun note(time: Long) = prefs.getString(noteKey(key, time), null)?.let(::shortNote).orEmpty()

    fun save(time: Long, duration: Long?, note: String? = null): String {
        val all = points()
        problem(all, time, duration)?.let { return it }
        val edit = prefs.edit().putString(key, (all + time).sorted().joinToString(","))
        val text = shortNote(note.orEmpty())
        if (text.isEmpty()) edit.remove(noteKey(key, time)) else edit.putString(noteKey(key, time), text)
        edit.apply()
        return "已保存书签 " + formatHms(time)
    }

    fun updateNote(time: Long, note: String): Boolean {
        if (time !in points()) return false
        val edit = prefs.edit()
        val value = shortNote(note)
        if (value.isEmpty()) edit.remove(noteKey(key, time)) else edit.putString(noteKey(key, time), value)
        edit.apply()
        return true
    }

    fun delete(time: Long) {
        val remaining = points() - time
        val edit = prefs.edit().remove(noteKey(key, time))
        if (remaining.isEmpty()) edit.remove(key) else edit.putString(key, remaining.joinToString(","))
        edit.apply()
    }

    companion object {
        const val NOTE_LIMIT = 48
        private val whitespace = Regex("[\\s\\p{Cc}\\p{Z}]+")
        fun noteKey(key: String, time: Long) = "note:$key:$time"
        fun clean(text: String) = text.replace(whitespace, " ").trim()

        fun shortNote(text: String): String {
            val value = clean(text)
            return if (value.codePointCount(0, value.length) <= NOTE_LIMIT) value
            else value.substring(0, value.offsetByCodePoints(0, NOTE_LIMIT))
        }

        fun problem(all: List<Long>, time: Long, duration: Long?): String? = when {
            time < 0L || duration != null && duration > 0 && time >= duration -> "请选择片内位置"
            time in all -> "此位置已有书签"
            all.size >= PlaybackPoints.LIMIT -> "每个分 P 最多 ${PlaybackPoints.LIMIT} 个书签，请先删除旧书签"
            else -> null
        }
    }
}

internal fun PlayerActivity.bookmarkTimedText(cue: SubtitleCue, label: String) {
    val engine = player ?: return
    if (initialSourcePending || currentCid <= 0L) return
    val duration = engine.duration.takeIf { it > 0L } ?: currentViewDurationMs
    val store = BookmarkStore(this, BiliClient.profileKey(), currentCid)
    if (duration != null && duration > 0 && cue.startMs >= duration) {
        AppToast.show(this, "此${label}超出视频时长")
        return
    }
    AppToast.show(this, store.save(cue.startMs / 1000 * 1000, duration, cue.text))
}
