package blbl.cat3399.feature.player.danmaku.model

internal sealed interface DanmakuInlineSegment {
    data class Text(
        val start: Int,
        val end: Int,
    ) : DanmakuInlineSegment

    data class Emote(
        val url: String,
    ) : DanmakuInlineSegment

    data object HighLikeIcon : DanmakuInlineSegment
}

/** Measurement, canvas fallback and cached bitmaps must all use the same text ranges. */
internal inline fun parseDanmakuSegments(
    text: String,
    icon: Boolean,
    lookup: (String) -> String?,
): List<DanmakuInlineSegment>? {
    if (!icon && '[' !in text) return null
    val out = ArrayList<DanmakuInlineSegment>(4)
    if (icon) out.add(DanmakuInlineSegment.HighLikeIcon)
    var cursor = 0
    var textStart = 0
    while (cursor < text.length) {
        val open = text.indexOf('[', cursor)
        if (open < 0) break
        val close = text.indexOf(']', open + 1)
        if (close < 0) break
        cursor = close + 1
        val url = lookup(text.substring(open, cursor)) ?: continue
        if (!url.startsWith("http")) continue
        if (open > textStart) out.add(DanmakuInlineSegment.Text(textStart, open))
        out.add(DanmakuInlineSegment.Emote(url))
        textStart = cursor
    }
    if (out.isEmpty()) return null
    if (textStart < text.length) out.add(DanmakuInlineSegment.Text(textStart, text.length))
    return out
}
