package blbl.cat3399.feature.player.danmaku

import blbl.cat3399.core.model.Danmaku

/** Input must be time-sorted and filtered. Anchor the window to the first visible message. */
fun mergeRepeatedDanmaku(sorted: List<Danmaku>, windowMs: Int = 3_000): List<Danmaku> {
    if (sorted.size < 2 || windowMs <= 0) return sorted
    val result = ArrayList<Danmaku>(sorted.size)
    val lastIndex = HashMap<Pair<Int, String>, Int>()
    val counts = IntArray(sorted.size)
    for (item in sorted) {
        if (item.mode !in 1..5 || item.text.isBlank()) {
            result.add(item)
            continue
        }
        val key = item.mode to item.text.trim()
        val index = lastIndex[key]
        if (index != null && item.timeMs - result[index].timeMs in 0..windowMs) {
            counts[index]++
        } else {
            lastIndex[key] = result.size
            result.add(item)
        }
    }
    result.indices.forEach { index ->
        if (counts[index] > 0) {
            val first = result[index]
            result[index] = first.copy(text = "${first.text} ×${counts[index] + 1}")
        }
    }
    return result
}
