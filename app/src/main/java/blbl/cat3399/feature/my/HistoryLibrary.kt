package blbl.cat3399.feature.my

import blbl.cat3399.core.model.HistoryEntry
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.feature.player.shouldAutoResumeTo

/** A listing without a part ID must let the player resolve history against the actual part. */
internal fun VideoCard.historyPositionMs(): Long? {
    if (progressFinished || (cid ?: 0L) <= 0L) return null
    val seconds = progressSec?.takeIf { it in 5L..(Long.MAX_VALUE / 1000L) } ?: return null
    return (seconds * 1000L).takeIf { shouldAutoResumeTo(it, durationSec * 1000L) }
}

internal enum class HistoryProgress { ALL, UNFINISHED, FINISHED, ON_AIR }

internal data class HistoryFilter(val text: String = "", val progress: HistoryProgress = HistoryProgress.ALL) {
    private val words = text.trim().split(spaces).filter(String::isNotBlank)
    val active get() = words.isNotEmpty() || progress != HistoryProgress.ALL

    fun accepts(entry: HistoryEntry): Boolean = when (entry) {
        is HistoryEntry.Video -> with(entry.card) {
            val include = when (progress) {
                HistoryProgress.ALL -> true
                HistoryProgress.UNFINISHED -> !progressFinished && (progressSec ?: 0L) > 0
                HistoryProgress.FINISHED -> progressFinished
                HistoryProgress.ON_AIR -> false
            }
            include && words.all { word ->
                matchesCreator(word, ownerName, ownerMid)
                    ?: (title.contains(word, true) || bvid.contains(word, true) ||
                        (aid != null && word.equals("av$aid", true)))
            }
        }
        is HistoryEntry.Live -> with(entry.card) {
            (progress == HistoryProgress.ALL || (progress == HistoryProgress.ON_AIR && isLive)) &&
                words.all { word ->
                    matchesCreator(word, uname, uid)
                        ?: (title.contains(word, true) || roomId.toString() == word ||
                            areaName?.contains(word, true) == true || parentAreaName?.contains(word, true) == true)
                }
        }
    }

    private fun matchesCreator(word: String, name: String, mid: Long?): Boolean? {
        if (word.startsWith('@')) return word.length > 1 && name.contains(word.drop(1), true)
        if (word.startsWith("uid", true)) {
            val id = word.drop(3).trimStart(':', '：').toLongOrNull()
            if (id != null && id > 0) return id == mid
        }
        return if (name.contains(word, true)) true else null
    }

    private companion object {
        val spaces = Regex("""[\s　]+""")
    }
}

/** The same rows back search results and the full list. A deletion survives later pages. */
internal class HistoryLibrary {
    private val entries = linkedMapOf<String, HistoryEntry>()
    private val removed = hashSetOf<String>()
    val size get() = entries.size

    fun clear() {
        entries.clear()
        removed.clear()
    }

    fun contains(key: String): Boolean = key in entries || key in removed

    fun append(page: List<HistoryEntry>, filter: HistoryFilter): List<HistoryEntry> =
        page.filter { entry ->
            val key = entry.stableKey()
            if (contains(key)) return@filter false
            entries[key] = entry
            filter.accepts(entry)
        }

    fun visible(filter: HistoryFilter): List<HistoryEntry> =
        if (filter.active) entries.values.filter(filter::accepts) else entries.values.toList()

    fun remove(key: String) {
        entries.remove(key)
        removed += key
    }

    fun refresh(recent: List<HistoryEntry>): Boolean {
        var changed = false
        for (entry in recent.distinctBy(HistoryEntry::stableKey)) {
            val key = entry.stableKey()
            val old = entries[key] ?: continue
            if (old == entry) continue
            entries[key] = entry
            changed = true
        }
        return changed
    }
}
