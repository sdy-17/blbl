package blbl.cat3399.core.prefs

/** The same key may be bound to two actions. The UI and both players share one decoded snapshot. */
internal class PlaybackShortcutIndex(
    private val decode: (String?) -> List<PlayerCustomShortcut> = PlayerCustomShortcutsStore::parse,
) {
    private var cachedRaw: String? = null
    private var snapshot: List<PlayerCustomShortcut> = emptyList()
    private var lookup: Map<Int, List<PlayerCustomShortcut>> = emptyMap()

    @Synchronized
    fun all(raw: String?): List<PlayerCustomShortcut> {
        if (raw != cachedRaw) {
            val parsed = if (raw.isNullOrBlank()) emptyList() else decode(raw)
            snapshot = java.util.Collections.unmodifiableList(parsed)
            lookup = parsed.groupBy { it.keyCode }.mapValues { java.util.Collections.unmodifiableList(it.value) }
            cachedRaw = raw
        }
        return snapshot
    }

    @Synchronized
    fun forKey(raw: String?, keyCode: Int): List<PlayerCustomShortcut> {
        all(raw)
        return lookup[keyCode].orEmpty()
    }
}

internal enum class PlaybackTool(val key: String, val title: String, val liveOnly: Boolean = false) {
    JUMP("jump_to_time", "跳到指定时间"),
    BOOKMARK("save_bookmark", "保存当前时间书签"),
    BOOKMARKS("open_bookmarks", "查看时间书签"),
    CHAPTERS("open_chapters", "打开视频章节"),
    PREVIOUS_CHAPTER("previous_chapter", "上一章"),
    NEXT_CHAPTER("next_chapter", "下一章"),
    SUBTITLES("browse_subtitles", "查找字幕"),
    DANMAKU("browse_danmaku", "查找弹幕"),
    LOOP("ab_loop", "A-B 片段循环"),
    TIMER("sleep_timer", "定时暂停"),
    LIVE_ROOMS("live_rooms", "直播 · 本机收藏", true),
    LIVE_AUDIO("live_audio_only", "直播 · 纯音频开关", true),
    LIVE_RECONNECT("live_reconnect", "直播 · 重新连接", true);

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun action(key: String): PlayerCustomShortcutAction.Tool? = byKey[key]?.let { PlayerCustomShortcutAction.Tool(it) }
    }
}
