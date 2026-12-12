package blbl.cat3399.feature.player

import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.core.model.isHighLiked
import blbl.cat3399.feature.player.danmaku.DanmakuLocalRules
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Snapshot of already shielded player segments. No network access and no separate text cache. */
internal class DanmakuTranscript private constructor(private val rows: List<Danmaku>) {
    val size get() = rows.size

    suspend fun search(query: String, likedOnly: Boolean): List<SubtitleCue> {
        val term = query.trim()
        if (term.isEmpty() && !likedOnly) return Cues(rows)
        val context = currentCoroutineContext()
        val matches = rows.filterIndexed { index, row ->
            if (index % 128 == 0) context.ensureActive()
            (!likedOnly || row.isHighLiked) && (term.isEmpty() || row.text.contains(term, ignoreCase = true))
        }
        return Cues(matches)
    }

    // RecyclerView only needs text and time for visible rows. Keep sender metadata out of the UI.
    private class Cues(private val items: List<Danmaku>) : AbstractList<SubtitleCue>() {
        override val size get() = items.size
        override fun get(index: Int): SubtitleCue {
            val item = items[index]
            val start = item.timeMs.toLong()
            return SubtitleCue(start, start + 1000L, item.text.trim())
        }
    }

    companion object {
        suspend fun read(
            segments: List<List<Danmaku>>,
            rules: DanmakuLocalRules,
            durationMs: Long?,
        ): DanmakuTranscript {
            val context = currentCoroutineContext()
            val rows = ArrayList<Danmaku>()
            var ordered = true
            for (segment in segments) {
                segment.forEachIndexed { index, item ->
                    if (index % 128 == 0) context.ensureActive()
                    if (item.timeMs < 0 || durationMs != null && durationMs > 0 && item.timeMs >= durationMs ||
                        item.text.length > 2048 || item.text.isBlank() || rules.blocks(item.text)
                    ) return@forEachIndexed
                    if (item.timeMs < (rows.lastOrNull()?.timeMs ?: 0)) ordered = false
                    rows.add(item)
                }
            }
            // Usually ordered by segment number already, except for overlapping segment boundaries.
            if (!ordered) rows.sortBy { it.timeMs }
            return DanmakuTranscript(rows)
        }
    }
}
