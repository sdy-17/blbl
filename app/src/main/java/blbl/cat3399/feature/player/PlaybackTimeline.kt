package blbl.cat3399.feature.player

import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.video.VideoChapter
import blbl.cat3399.core.api.video.VideoPlayerInfo
import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.core.net.BiliClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

// One cache per playback. Captions, resume and chapter navigation share a metadata response.
internal class PlaybackTimeline {
    val loop = PlaybackLoop()
    private val lock = Mutex()
    private var cached: VideoPlayerInfo? = null
    var chapters: List<VideoChapter> = emptyList()
        private set
    var chaptersFromDescription = false
        private set
    private var chapterMarks = FloatArray(0)
    private var marksDuration = -1L
    private val heat = PlaybackHeat()
    private var awaitingDuration = false

    suspend fun info(bvid: String, cid: Long): VideoPlayerInfo = lock.withLock {
        cached?.takeIf { it.request.bvid == bvid && it.request.cid == cid }
            ?: BiliApi.videoPlayerInfo(bvid, cid).also { cached = it }
    }

    suspend fun loadChapters(activity: PlayerActivity, bvid: String, cid: Long) {
        val result = try {
            withContext(Dispatchers.IO) { info(bvid, cid).chapters }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList() // Keep locally available description timestamps usable on API failure.
        }
        if (activity.timeline !== this || activity.currentCid != cid) return
        val duration = activity.timelineDuration()
        val official = result.filter { duration <= 0 || it.startMs < duration }
        val selected = if (official.isNotEmpty()) official else {
            val detail = activity.currentVideoDetail ?: return
            if (activity.isPgcLikePlayback() || detail.bvid != bvid || detail.pages.singleOrNull()?.cid != cid) return
            withContext(Dispatchers.Default) { ChapterNavigation.descriptionChapters(detail.description, duration) }
        }
        if (selected.isEmpty() || activity.timeline !== this || activity.currentCid != cid) return
        chapters = selected
        chaptersFromDescription = official.isEmpty()
        marksDuration = -1L
        draw(activity)
        (activity.binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { activity.refreshSettings(it) }
    }

    fun resetHeat(activity: PlayerActivity) {
        heat.reset()
        draw(activity)
    }

    fun include(activity: PlayerActivity, segment: Int, items: List<Danmaku>) {
        if (items.isEmpty() || !BiliClient.prefs.timelineHeatEnabled) return
        val duration = activity.timelineDuration()
        if (duration <= 0L) {
            awaitingDuration = true
            return
        }
        activity.lifecycleScope.launch {
            if (heat.include(segment, duration, items) && activity.timeline === this@PlaybackTimeline) draw(activity)
        }
    }

    fun onDurationAvailable(activity: PlayerActivity) {
        if (!awaitingDuration) return
        awaitingDuration = false
        draw(activity)
        // Segments already accepted by the loader won't be fetched again.
        activity.danmakuSegmentItems.forEach { (segment, items) -> include(activity, segment, items) }
    }

    fun timeText(pos: Long, duration: Long): String {
        val clock = "${formatHms(pos)} / ${formatHms(duration)}"
        val chapter = chapters.getOrNull(ChapterNavigation.indexAt(chapters, pos)) ?: return clock
        return "$clock  ·  ${chapter.title.take(16)}"
    }

    fun draw(activity: PlayerActivity) {
        val duration = activity.timelineDuration()
        if (duration != marksDuration) {
            marksDuration = duration
            chapterMarks = if (duration <= 0) FloatArray(0) else chapters.filter { it.startMs in 1 until duration }
                .map { it.startMs.toFloat() / duration }.toFloatArray()
        }
        if (duration <= 0L && chapters.isNotEmpty()) awaitingDuration = true
        val loopMarks = loop.marks(duration)
        activity.binding.seekProgress.setTimeline(chapterMarks, heat.values, loopMarks)
        activity.binding.progressSeekOsd.setTimeline(chapterMarks, heat.values, loopMarks)
    }

    private fun PlayerActivity.timelineDuration(): Long =
        player?.duration?.takeIf { it > 0 } ?: currentViewDurationMs ?: 0L
}

/** Main-thread state. Only the per-segment counting runs on the worker dispatcher. */
internal class PlaybackHeat(
    private val size: Int = 240,
    private val countDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val included = mutableSetOf<Int>()
    private var histogram = IntArray(size)
    var values = FloatArray(0)
        private set

    fun reset() {
        included.clear()
        histogram = IntArray(size)
        values = FloatArray(0)
    }

    suspend fun include(segment: Int, duration: Long, items: List<Danmaku>): Boolean {
        if (duration <= 0L || items.isEmpty() || !included.add(segment)) return false
        val target = histogram
        val counts = withContext(countDispatcher) { heatCounts(duration, items, size) }
        // Changing the shield replaces the histogram even when the current video stays the same.
        if (target !== histogram) return false
        for (index in target.indices) target[index] += counts[index]
        val peak = target.maxOrNull()?.coerceAtLeast(3) ?: 3
        values = FloatArray(size) { sqrt(target[it].toFloat() / peak) }
        return true
    }
}

internal fun heatCounts(duration: Long, items: List<Danmaku>, size: Int): IntArray {
    val counts = IntArray(size)
    if (duration <= 0 || size == 0) return counts
    for (item in items) {
        val time = item.timeMs.toLong()
        if (time in 0 until duration) counts[(time * size / duration).toInt()]++
    }
    return counts
}

// Use the free space above the track and keep sponsor intervals, playhead and hit area unchanged.
internal class TimelineLayer {
    private var marks = FloatArray(0)
    private var heat = FloatArray(0)
    private var loop = FloatArray(0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val empty get() = marks.isEmpty() && heat.isEmpty() && loop.isEmpty()

    fun set(chapters: FloatArray, counts: FloatArray, loopMarks: FloatArray) {
        marks = chapters
        heat = counts
        loop = loopMarks
    }

    fun draw(canvas: Canvas, view: View, top: Float, bottom: Float, left: Float, width: Float) {
        if (empty) return
        val density = view.resources.displayMetrics.density
        val rtl = view.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val height = (top - density).coerceIn(0f, 11f * density)
        if (heat.isNotEmpty() && height > 0f) {
            val step = width / heat.size
            paint.color = 0xB0F974A1.toInt()
            for (i in heat.indices) {
                if (heat[i] <= 0f) continue
                val x = left + (if (rtl) heat.lastIndex - i else i) * step
                canvas.drawRect(x, top - density - height * heat[i], x + step, top - density, paint)
            }
        }
        paint.color = 0xE6FFFFFF.toInt()
        for (mark in marks) {
            val x = left + (if (rtl) 1f - mark else mark) * width
            canvas.drawRect(x - density, top - 2 * density, x + density, bottom + density, paint)
        }
        if (loop.isEmpty()) return
        paint.color = 0xFF54E8CB.toInt()
        val y = (top - 4f * density).coerceAtLeast(0f)
        var previous = 0f
        for (index in loop.indices) {
            val x = left + (if (rtl) 1f - loop[index] else loop[index]) * width
            if (index == 1) canvas.drawRect(minOf(previous, x), y, maxOf(previous, x), y + 2f * density, paint)
            canvas.drawRect(x - 1.5f * density, y - density, x + 1.5f * density, bottom + 2f * density, paint)
            previous = x
        }
    }
}
