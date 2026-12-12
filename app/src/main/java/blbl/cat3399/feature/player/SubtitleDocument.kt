package blbl.cat3399.feature.player

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.math.roundToLong
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.encodeUtf8

internal data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

internal data class SubtitleDocument(val file: File, val cues: List<SubtitleCue>)

internal data class SubtitleMedia(val profile: String, val source: String, val bvid: String, val cid: Long) {
    fun fileName(item: SubtitleItem): String {
        val key = listOf(profile, source, bvid, cid, item.lan, item.url).joinToString("\u0000")
        return key.encodeUtf8().sha256().hex() + ".vtt"
    }
}

private const val MAX_LINES = 20_000
private const val MAX_LINE_LENGTH = 2048
private const val MAX_TIME_MS = 360_000_000L // fixed two-digit hours
private const val MAX_VTT_BYTES = 4 * 1024 * 1024
internal const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024

internal fun parseSubtitleCues(body: JSONArray): List<SubtitleCue> {
    if (body.length() !in 1..MAX_LINES) return emptyList()
    val cues = ArrayList<SubtitleCue>(body.length())
    for (i in 0 until body.length()) {
        val line = body.optJSONObject(i) ?: continue
        val from = line.optDouble("from", -1.0)
        val to = line.optDouble("to", -1.0)
        if (!from.isFinite() || !to.isFinite() || from < 0 || to <= from) continue
        val start = (from * 1000).roundToLong()
        val end = (to * 1000).roundToLong()
        if (end <= start || end >= MAX_TIME_MS) continue
        val content = (line.opt("content") as? String)?.trim() ?: continue
        if (content.isBlank() || content.length > MAX_LINE_LENGTH) continue
        cues += SubtitleCue(start, end, content.replace('\r', ' ').replace('\n', ' ').replace('\u0000', ' '))
    }
    cues.sortBy { it.startMs }
    return cues
}

internal fun List<SubtitleCue>.searchSubtitles(query: String): List<SubtitleCue> {
    val term = query.trim()
    return if (term.isEmpty()) this else filter { it.text.contains(term, ignoreCase = true) }
}

// Prefer the cue currently shown. In a gap, move to the next sentence rather than an old one.
internal fun List<SubtitleCue>.subtitleIndexAt(positionMs: Long): Int {
    if (isEmpty()) return -1
    var next = 0
    var upper = size
    while (next < upper) {
        val mid = (next + upper) ushr 1
        if (this[mid].startMs <= positionMs) next = mid + 1 else upper = mid
    }
    if (next > 0 && this[next - 1].endMs > positionMs) return next - 1
    return next.coerceAtMost(lastIndex)
}

private fun StringBuilder.appendTime(ms: Long) {
    fun pair(n: Long) {
        if (n < 10) append('0')
        append(n)
    }
    pair(ms / 3_600_000)
    append(':')
    pair(ms / 60_000 % 60)
    append(':')
    pair(ms / 1000 % 60)
    append('.')
    append(ms / 100 % 10)
    pair(ms % 100)
}

internal fun buildWebVtt(cues: List<SubtitleCue>): String = buildString {
    if (cues.isEmpty()) return@buildString
    // Count in the legal WebVTT header text lets us reject truncated cache entries.
    append("WEBVTT ").append(cues.size).append("\n\n")
    for (cue in cues) {
        appendTime(cue.startMs)
        append(" --> ")
        appendTime(cue.endMs)
        append('\n')
        append(cue.text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
        append("\n\n")
        if (length > MAX_VTT_BYTES) throw IOException("Subtitle too large")
    }
}

private fun parseTime(value: String): Long {
    require(value.length == 12 && value[2] == ':' && value[5] == ':' && value[8] == '.')
    val hours = value.substring(0, 2).toInt()
    val minutes = value.substring(3, 5).toInt()
    val seconds = value.substring(6, 8).toInt()
    val millis = value.substring(9).toInt()
    require(hours >= 0 && minutes in 0..59 && seconds in 0..59 && millis >= 0)
    return ((hours * 60L + minutes) * 60 + seconds) * 1000 + millis
}

// Only read the single-line WebVTT dialect we emit. Other files are treated as a cache miss.
private fun readCues(file: File): List<SubtitleCue> = file.bufferedReader().use { reader ->
    val header = reader.readLine().orEmpty()
    require(header.startsWith("WEBVTT "))
    val count = header.substringAfter(' ').toInt()
    require(count in 1..MAX_LINES && reader.readLine() == "")
    val cues = ArrayList<SubtitleCue>(count)
    repeat(count) {
        val line = reader.readLine().orEmpty()
        require(line.length == 29 && line.substring(12, 17) == " --> ")
        val start = parseTime(line.substring(0, 12))
        val end = parseTime(line.substring(17))
        require(end > start && start >= (cues.lastOrNull()?.startMs ?: 0L))
        val text = reader.readLine().orEmpty().replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        require(text.isNotBlank() && text.length <= MAX_LINE_LENGTH && reader.readLine() == "")
        cues += SubtitleCue(start, end, text)
    }
    require(reader.readLine() == null)
    cues
}

/** All disk, hashing and parsing work runs in the caller's IO context. One hot track per player. */
internal class SubtitleCache {
    private val lock = Mutex()
    private var hot: SubtitleDocument? = null
    private var hotStamp = 0L

    suspend fun load(
        directory: File,
        media: SubtitleMedia,
        item: SubtitleItem,
        download: suspend (url: String, maxBytes: Int) -> ByteArray,
    ): SubtitleDocument = lock.withLock {
        val file = File(directory, media.fileName(item))
        val stamp = file.lastModified()
        if (System.currentTimeMillis() - stamp in 0 until TTL && file.length() in 1..MAX_VTT_BYTES.toLong()) {
            hot?.takeIf { it.file == file && hotStamp == stamp }?.let { return@withLock it }
            val cached = runCatching { readCues(file) }.getOrNull()
            if (cached != null) return@withLock remember(file, cached)
        }
        val bytes = download(item.url, MAX_SUBTITLE_BYTES)
        currentCoroutineContext().ensureActive()
        require(bytes.size in 1..MAX_SUBTITLE_BYTES)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        val body = json.optJSONArray("body") ?: json.optJSONObject("data")?.optJSONArray("body")
        val cues = body?.let(::parseSubtitleCues).orEmpty()
        if (cues.isEmpty()) throw IOException("No usable subtitles")
        val vtt = buildWebVtt(cues).toByteArray(Charsets.UTF_8)
        if (vtt.size > MAX_VTT_BYTES) throw IOException("Subtitle too large")
        currentCoroutineContext().ensureActive()
        directory.mkdirs()
        val temp = File.createTempFile("track", ".tmp", directory)
        try {
            temp.writeBytes(vtt)
            currentCoroutineContext().ensureActive()
            if (!temp.renameTo(file)) throw IOException("Cannot save subtitles")
        } finally {
            temp.delete()
        }
        prune(directory, file)
        remember(file, cues)
    }

    private fun remember(file: File, cues: List<SubtitleCue>): SubtitleDocument {
        hotStamp = file.lastModified()
        return SubtitleDocument(file, cues).also { hot = it }
    }

    private fun prune(directory: File, keep: File) {
        val now = System.currentTimeMillis()
        var size = keep.length()
        var count = 1
        val files = directory.listFiles()?.filter { it != keep } ?: return
        for (file in files.sortedByDescending { it.lastModified() }) {
            val age = now - file.lastModified()
            if (file.extension == "tmp" && age > TTL) file.delete()
            if (file.extension != "vtt") continue
            if (age !in 0 until TTL || count >= 24 || size + file.length() > 16 * 1024 * 1024) {
                file.delete()
            } else {
                size += file.length()
                count++
            }
        }
    }

    private companion object {
        const val TTL = 12 * 60 * 60 * 1000L
    }
}
