package blbl.cat3399.feature.player.danmaku

import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.core.prefs.AppPrefs
import kotlin.math.ceil

enum class DanmakuSubtitleProtection(val key: String) {
    OFF("off"), AUTO("auto"), ALWAYS("always");

    companion object {
        fun fromKey(key: String): DanmakuSubtitleProtection = entries.firstOrNull { it.key == key } ?: OFF
    }
}

/** Applied by the layout thread. The original stream remains intact for seeking or changing rules. */
data class DanmakuLocalRules(
    val keywords: List<String> = emptyList(),
    val maxVisible: Int = 0,
    val subtitleProtection: DanmakuSubtitleProtection = DanmakuSubtitleProtection.OFF,
) {
    fun full(visible: Int): Boolean = maxVisible > 0 && visible >= maxVisible

    fun blocks(text: String): Boolean {
        // No regex compilation or lowercased string allocation in the rendering path.
        for (i in keywords.indices) {
            if (text.contains(keywords[i], ignoreCase = true)) return true
        }
        return false
    }

    /** After a seek, start with the most recent unblocked messages, then lay them out in time order. */
    internal inline fun rebuildStart(first: Int, end: Int, textAt: (Int) -> String?): Int {
        if (maxVisible <= 0 || end - first <= maxVisible) return first
        var count = 0
        var start = end
        for (i in end - 1 downTo first) {
            val text = textAt(i) ?: continue
            if (text.isBlank() || blocks(text)) continue
            start = i
            if (++count == maxVisible) break
        }
        return start
    }

    fun withDisplaySettings(limit: Int, protection: String): DanmakuLocalRules = copy(
        maxVisible = limit.takeIf { it in visibleLimits } ?: 0,
        subtitleProtection = DanmakuSubtitleProtection.fromKey(protection),
    )

    fun editKeywords(index: Int?, input: String): List<String>? {
        val updated = keywords.toMutableList()
        if (index == null) updated.add(input)
        else if (index in updated.indices) updated[index] = input
        else return null
        return parseKeywords(updated.joinToString("\n"))
    }

    override fun toString() = "DanmakuLocalRules(keywordCount=${keywords.size}, maxVisible=$maxVisible, protection=$subtitleProtection)"

    companion object {
        val visibleLimits = listOf(0, 5, 10, 20, 30, 50, 80)
        const val MAX_KEYWORDS = 50
        const val MAX_KEYWORD_LENGTH = 40
        private val separators = Regex("[,，、;；\\n\\r]")

        fun parseKeywords(raw: String): List<String>? {
            val words = LinkedHashMap<String, String>()
            for (part in raw.splitToSequence(separators)) {
                val word = part.trim()
                if (word.isEmpty()) continue
                if (word.length > MAX_KEYWORD_LENGTH) return null
                words.getOrPut(word.lowercase()) { word }
                if (words.size > MAX_KEYWORDS) return null
            }
            return words.values.toList()
        }

        fun fromPrefs(prefs: AppPrefs): DanmakuLocalRules =
            DanmakuLocalRules(keywords = parseKeywords(prefs.danmakuBlockedKeywords.joinToString("\n")).orEmpty())
                .withDisplaySettings(prefs.danmakuMaxVisible, prefs.danmakuSubtitleProtection)
    }
}

/** Keep the original media timestamp so a seek restores elapsed travel and remaining lifetime. */
internal fun Danmaku.startAtSeek(nowMs: Int, rollingDurationMs: Int, fixedDurationMs: Int): Int {
    val lifetime = if (mode == 4 || mode == 5) fixedDurationMs else rollingDurationMs
    return if (timeMs >= 0 && timeMs <= nowMs && nowMs - timeMs < lifetime) timeMs else -1
}

/** Reserve two subtitle lines including outline and spacing. Never shrink a smaller user area twice. */
internal fun danmakuUsableHeight(
    height: Int,
    topInset: Int,
    bottomInset: Int,
    area: Float,
    protection: DanmakuSubtitleProtection,
    subtitleTextPx: Float,
    subtitlePaddingFraction: Float,
): Int {
    val belowTop = (height - topInset).coerceAtLeast(0)
    val normal = ((belowTop - bottomInset).coerceAtLeast(0) * area.coerceIn(0f, 1f)).toInt()
    if (protection == DanmakuSubtitleProtection.OFF) return normal
    val soft = if (subtitleTextPx > 0f) {
        ceil(height * subtitlePaddingFraction.coerceIn(0f, 0.30f) + subtitleTextPx * 2.8f).toInt()
    } else 0
    val reserved = if (protection == DanmakuSubtitleProtection.ALWAYS) maxOf(soft, height / 4) else soft
    return minOf(normal, (belowTop - reserved).coerceAtLeast(0))
}
