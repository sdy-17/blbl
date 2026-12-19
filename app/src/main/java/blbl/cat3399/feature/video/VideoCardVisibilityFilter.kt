package blbl.cat3399.feature.video

import blbl.cat3399.core.model.VideoCard

/** Lists such as history, favorites and watch-later only remove duplicates. */
object VideoCardVisibilityFilter {
    fun filterVisibleFresh(cards: List<VideoCard>, loadedStableKeys: Set<String>): List<VideoCard> {
        val seen = HashSet<String>(cards.size)
        return cards.filter { card ->
            val key = card.stableKey()
            key !in loadedStableKeys && seen.add(key)
        }
    }
}

internal data class RecommendationRules(
    val videos: Map<String, String> = emptyMap(),
    val creators: Map<String, String> = emptyMap(),
    val keywords: Set<String> = emptySet(),
    val minimumSeconds: Int = 0,
    val minimumViews: Long = 0,
    val accountBlockedMids: Set<Long> = emptySet(),
) {
    fun accepts(card: VideoCard): Boolean =
        card.stableKey() !in videos &&
            creatorKey(card) !in creators &&
            (card.ownerMid == null || card.ownerMid !in accountBlockedMids) &&
            (card.durationSec <= 0 || card.durationSec >= minimumSeconds) &&
            (card.view == null || card.view < 0 || card.view >= minimumViews) &&
            keywords.none { card.title.contains(it, ignoreCase = true) }

    fun hide(card: VideoCard): RecommendationRules {
        val key = card.stableKey()
        val updated = LinkedHashMap(videos)
        updated.remove(key)
        updated[key] = card.title.ifBlank { key }.take(100)
        while (updated.size > 500) updated.remove(updated.keys.first())
        return copy(videos = updated)
    }

    fun blockCreator(card: VideoCard): RecommendationRules {
        val key = creatorKey(card)
        if (key.isBlank()) return this
        return copy(creators = creators + (key to card.ownerName.ifBlank { key }))
    }

    fun addKeyword(input: String): RecommendationRules {
        val word = input.trim().take(64)
        if (word.isBlank() || keywords.any { it.equals(word, ignoreCase = true) }) return this
        return copy(keywords = keywords + word)
    }

    companion object {
        fun creatorKey(card: VideoCard): String {
            card.ownerMid?.takeIf { it > 0 }?.let { return "mid:$it" }
            val name = card.ownerName.trim()
            return if (name.isBlank()) "" else "name:$name"
        }
    }
}
