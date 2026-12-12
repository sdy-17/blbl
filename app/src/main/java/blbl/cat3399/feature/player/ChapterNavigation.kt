package blbl.cat3399.feature.player

import blbl.cat3399.core.api.video.VideoChapter

/** Only read explicit lists. A video description is shared by all parts, so it cannot disambiguate them. */
internal object ChapterNavigation {
    private val timedLine = Regex(
        """^(?:[-*•·]\s*)?[\[【（(]?(\d{1,3}):(\d{2})(?::(\d{2}))?(?:[\]】）)]\s*|[\s\-–—|｜、]+)(.+)$"""
    )

    fun descriptionChapters(text: String?, durationMs: Long): List<VideoChapter> {
        if (text.isNullOrBlank() || durationMs <= 0) return emptyList()
        val chapters = ArrayList<VideoChapter>()
        for (line in text.take(32_768).lineSequence().take(512)) {
            val raw = line.trim()
            if (raw.length !in 5..256) continue
            val match = timedLine.matchEntire(raw.replace('：', ':')) ?: continue
            val (head, middle, tail, _) = match.destructured
            val part = middle.toIntOrNull() ?: continue
            val leading = head.toLongOrNull() ?: continue
            val seconds = if (tail.isEmpty()) {
                if (part >= 60) continue
                leading * 60 + part
            } else {
                val end = tail.toIntOrNull() ?: continue
                if (part >= 60 || end >= 60) continue
                leading * 3600 + part * 60 + end
            }
            val title = raw.substring(match.groups[4]!!.range).trimStart(' ', '-', '–', '—', '|', '｜', '、')
            if (title.isBlank() || seconds * 1000 >= durationMs || title.startsWith("http", ignoreCase = true)) continue
            if (chapters.isEmpty() && seconds > 60) continue
            if (chapters.isNotEmpty() && seconds * 1000 <= chapters.last().startMs) return emptyList()
            chapters += VideoChapter(seconds * 1000, title.take(120))
            if (chapters.size == 128) break
        }
        return if (chapters.size >= 2) chapters else emptyList()
    }

    // Called on every visible playback tick. Chapters from either source are unique and ordered.
    fun indexAt(chapters: List<VideoChapter>, positionMs: Long): Int {
        var low = 0
        var high = chapters.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (chapters[mid].startMs <= positionMs) low = mid + 1 else high = mid
        }
        return low - 1
    }
}
