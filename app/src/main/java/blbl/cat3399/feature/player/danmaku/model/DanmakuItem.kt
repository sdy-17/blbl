package blbl.cat3399.feature.player.danmaku.model

import android.graphics.Bitmap
import blbl.cat3399.core.emote.ReplyEmotePanelRepository
import blbl.cat3399.core.model.Danmaku
import blbl.cat3399.core.model.isHighLiked

internal enum class DanmakuKind {
    SCROLL,
    TOP,
    BOTTOM,
}

internal enum class DanmakuCacheState {
    Init,
    Rendering,
    Rendered,
    Error,
}

internal class DanmakuItem(
    val data: Danmaku,
) {
    // Measurement belongs to the action thread.
    var measuredWidthPx: Float = Float.NaN
    var measureGeneration: Int = -1

    @Volatile var cacheBitmap: Bitmap? = null
        private set
    @Volatile var cacheGeneration: Int = -1
        private set
    @Volatile var cacheState: DanmakuCacheState = DanmakuCacheState.Init
        private set
    @Volatile private var cacheVersion: Int = 0

    // The same item can leave and re-enter the scene within a single style generation.
    // Serialize only handoff and invalidation, never bitmap drawing or measurement.
    @Synchronized
    fun beginCacheBuild(): Int {
        check(cacheState == DanmakuCacheState.Init)
        cacheState = DanmakuCacheState.Rendering
        return cacheVersion
    }

    fun isBuildingCache(version: Int): Boolean =
        cacheVersion == version && cacheState == DanmakuCacheState.Rendering

    @Synchronized
    fun finishCacheBuild(version: Int, generation: Int, bitmap: Bitmap?): Boolean {
        if (!isBuildingCache(version)) return false
        cacheGeneration = generation
        cacheBitmap = bitmap
        cacheState = if (bitmap == null) DanmakuCacheState.Error else DanmakuCacheState.Rendered
        return true
    }

    @Synchronized
    fun releaseCache(): Bitmap? {
        cacheVersion++
        val old = cacheBitmap
        cacheBitmap = null
        cacheGeneration = -1
        cacheState = DanmakuCacheState.Init
        return old
    }

    private val mayHaveEmotes = '[' in data.text
    @Volatile private var inlineCache: InlineCache? = null

    // The cache and draw threads may observe different styles while a setting is changing.
    private class InlineCache(val icon: Boolean, val version: Int, val parts: List<DanmakuInlineSegment>?)

    fun inlineSegments(showHighLikeIcon: Boolean): List<DanmakuInlineSegment>? {
        val icon = showHighLikeIcon && data.isHighLiked
        if (!icon && !mayHaveEmotes) return null
        val version = if (mayHaveEmotes) ReplyEmotePanelRepository.version() else 0
        val previous = inlineCache
        if (previous != null && previous.icon == icon && previous.version == version) return previous.parts
        val parts = parseDanmakuSegments(data.text, icon) { ReplyEmotePanelRepository.urlForToken(it) }
        inlineCache = InlineCache(icon, version, parts)
        return parts
    }

    // ---- Active state (action thread only) ----
    var kind: DanmakuKind = DanmakuKind.SCROLL
    var lane: Int = 0
    var startTimeMs: Int = 0
    var durationMs: Int = 0
    var pxPerMs: Float = 0f
    var textWidthPx: Float = 0f
    var layoutTopPx: Float = 0f

    fun timeMs(): Int = data.timeMs
}
