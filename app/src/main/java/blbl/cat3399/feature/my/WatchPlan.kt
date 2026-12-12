package blbl.cat3399.feature.my

import blbl.cat3399.core.model.VideoCard

/**
 * Maximize the time used without exceeding the viewer's budget. Each reachable sum
 * records only its first path, retaining the user's chosen order for equal results.
 */
internal fun fitWatchTime(cards: List<VideoCard>, speed: Float, minutes: Int, allowResume: Boolean = true): List<VideoCard> {
    if (minutes <= 0) return cards
    val limit = minutes.coerceAtMost(120) * 60
    val chosen = IntArray(limit + 1) { -1 }
    val durations = IntArray(cards.size)
    chosen[0] = 0
    var reachable = 0
    for ((index, card) in cards.withIndex()) {
        if (card.progressFinished) continue
        val duration = card.remainingSeconds(speed, allowResume)?.takeIf { it in 1L..limit.toLong() }?.toInt() ?: continue
        durations[index] = duration
        for (sum in minOf(limit, reachable + duration) downTo duration) {
            if (chosen[sum] < 0 && chosen[sum - duration] >= 0) {
                chosen[sum] = index
                if (sum > reachable) reachable = sum
            }
        }
        if (reachable == limit) break
    }
    val matches = ArrayList<VideoCard>()
    while (reachable > 0) {
        val index = chosen[reachable]
        matches.add(cards[index])
        reachable -= durations[index]
    }
    matches.reverse()
    return matches
}
