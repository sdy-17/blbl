package blbl.cat3399.core.api

/** Keep a single date range across pages, retries and the resulting playback queue. */
data class VideoSearchFilters(
    val duration: Int = 0,
    val tid: Int = 0,
    val days: Int = 0,
    val untilSec: Long = System.currentTimeMillis() / 1000,
) {
    internal fun parameters(): Map<String, String> = buildMap {
        if (duration in 1..4) put("duration", duration.toString())
        if (tid > 0) put("tids", tid.toString())
        if (days > 0) {
            put("pubtime_begin_s", (untilSec - days * 86_400L).coerceAtLeast(0).toString())
            put("pubtime_end_s", untilSec.toString())
        }
    }
}
