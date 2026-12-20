package blbl.cat3399.feature.player.danmaku

import android.graphics.Typeface
import android.util.DisplayMetrics
import android.util.TypedValue
import blbl.cat3399.core.prefs.AppPrefs

enum class DanmakuLaneDensity(
    val prefValue: String,
    val laneHeightFactor: Float,
) {
    Sparse(AppPrefs.DANMAKU_LANE_DENSITY_SPARSE, 1.25f),
    Standard(AppPrefs.DANMAKU_LANE_DENSITY_STANDARD, 1.0f),
    Dense(AppPrefs.DANMAKU_LANE_DENSITY_DENSE, 0.85f),
    ;

    companion object {
        fun fromPrefValue(value: String): DanmakuLaneDensity =
            when (value.trim()) {
                AppPrefs.DANMAKU_LANE_DENSITY_SPARSE -> Sparse
                AppPrefs.DANMAKU_LANE_DENSITY_DENSE -> Dense
                else -> Standard
            }
    }
}

enum class DanmakuFontWeight(
    val prefValue: String,
    val typeface: Typeface,
) {
    Normal(AppPrefs.DANMAKU_FONT_WEIGHT_NORMAL, Typeface.DEFAULT),
    Bold(AppPrefs.DANMAKU_FONT_WEIGHT_BOLD, Typeface.DEFAULT_BOLD),
    ;

    companion object {
        fun fromPrefValue(value: String): DanmakuFontWeight =
            when (value.trim()) {
                AppPrefs.DANMAKU_FONT_WEIGHT_NORMAL -> Normal
                else -> Bold
            }
    }
}

internal fun mayContainEmote(text: String): Boolean {
    val open = text.indexOf('[')
    return open >= 0 && text.indexOf(']', open + 2) > open + 1
}

data class DanmakuConfig(
    val enabled: Boolean,
    val opacity: Float,
    val textSizeSp: Float,
    val fontWeight: DanmakuFontWeight,
    val strokeWidthPx: Int,
    val speedLevel: Int,
    val area: Float,
    val laneDensity: DanmakuLaneDensity,
    val showHighLikeIcon: Boolean,
    val localRules: DanmakuLocalRules = DanmakuLocalRules(),
    val subtitleTextSizeSp: Float = 0f,
    val subtitleBottomPaddingFraction: Float = 0f,
) {
    internal val twoRows: Boolean get() = area == AppPrefs.DANMAKU_AREA_TWO_ROWS

    internal fun usableHeight(height: Int, top: Int, bottom: Int, metrics: DisplayMetrics): Int =
        danmakuUsableHeight(
            height, top, bottom, if (twoRows) 1f else area, localRules.subtitleProtection,
            if (subtitleTextSizeSp > 0f) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, subtitleTextSizeSp, metrics) else 0f,
            subtitleBottomPaddingFraction,
        )
}

data class DanmakuSessionSettings(
    val enabled: Boolean,
    val opacity: Float,
    val textSizeSp: Float,
    val fontWeight: DanmakuFontWeight,
    val strokeWidthPx: Int,
    val speedLevel: Int,
    val area: Float,
    val laneDensity: DanmakuLaneDensity,
    val followBiliShield: Boolean = true,
    val showHighLikeIcon: Boolean = true,
    val aiShieldEnabled: Boolean = false,
    val aiShieldLevel: Int = 3,
    val allowScroll: Boolean = true,
    val allowTop: Boolean = true,
    val allowBottom: Boolean = true,
    val allowColor: Boolean = true,
    val allowSpecial: Boolean = true,
    val localRules: DanmakuLocalRules = DanmakuLocalRules(),
) {
    // The provider is called on every draw. Session copies start with an empty cache.
    @Volatile private var lastConfig: DanmakuConfig? = null

    fun toConfig(
        subtitlesActive: Boolean = false,
        subtitleTextSizeSp: Float = 26f,
        subtitleBottomPaddingFraction: Float = 0.16f,
    ): DanmakuConfig {
        val avoid = subtitlesActive && localRules.subtitleProtection != DanmakuSubtitleProtection.OFF
        val size = if (avoid) subtitleTextSizeSp.takeIf { it.isFinite() }?.coerceIn(10f, 60f) ?: 26f else 0f
        val padding = if (avoid) subtitleBottomPaddingFraction.takeIf { it.isFinite() }?.coerceIn(0f, 0.30f) ?: 0.16f else 0f
        lastConfig?.let { if (it.subtitleTextSizeSp == size && it.subtitleBottomPaddingFraction == padding) return it }
        return DanmakuConfig(
            enabled = enabled,
            opacity = opacity,
            textSizeSp = textSizeSp,
            fontWeight = fontWeight,
            strokeWidthPx = strokeWidthPx,
            speedLevel = speedLevel,
            area = area,
            laneDensity = laneDensity,
            showHighLikeIcon = showHighLikeIcon,
            localRules = localRules,
            subtitleTextSizeSp = size,
            subtitleBottomPaddingFraction = padding,
        ).also { lastConfig = it }
    }
}
