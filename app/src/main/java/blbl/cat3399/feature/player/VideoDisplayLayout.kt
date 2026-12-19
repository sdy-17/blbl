package blbl.cat3399.feature.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
enum class PlayerVideoResizeMode(
    val prefValue: String,
    val label: String,
    val aspectResizeMode: Int,
) {
    FIT(
        prefValue = "fit",
        label = "适应画面（完整显示）",
        aspectResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    ),
    ZOOM(
        prefValue = "zoom",
        label = "铺满屏幕（裁切）",
        aspectResizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
    ),
    FILL(
        prefValue = "fill",
        label = "拉伸铺满",
        aspectResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL,
    ),
    ;

    companion object {
        fun fromPrefValue(raw: String?): PlayerVideoResizeMode {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.prefValue == normalized } ?: FIT
        }
    }
}

/**
 * Resolves the true display width/height (in square pixels) for a decoded video frame,
 * accounting for pixel aspect ratio (SAR), unapplied rotation degrees, and optional
 * container dimension metadata from Bilibili (e.g. rotated portrait videos).
 */
internal fun resolveEffectiveVideoDimensions(
    width: Int,
    height: Int,
    pixelWidthHeightRatio: Float = 1f,
    unappliedRotationDegrees: Int = 0,
    hintWidth: Int = 0,
    hintHeight: Int = 0,
    hintRotate: Int = 0,
): Pair<Int, Int> {
    val safeRatio =
        if (pixelWidthHeightRatio.isFinite() && pixelWidthHeightRatio > 0.05f && pixelWidthHeightRatio < 20f) {
            pixelWidthHeightRatio
        } else {
            1f
        }

    val hintSwapped = hintRotate == 1 || (hintRotate % 180) != 0
    val effHintW = if (hintSwapped) hintHeight else hintWidth
    val effHintH = if (hintSwapped) hintWidth else hintHeight
    val hasValidHint = effHintW > 0 && effHintH > 0

    if (width <= 0 || height <= 0) {
        return if (hasValidHint) effHintW to effHintH else 0 to 0
    }

    val scaledW = (width * safeRatio).roundToInt().coerceAtLeast(1)
    val scaledH = height.coerceAtLeast(1)
    val rotationSwapped = (unappliedRotationDegrees % 180) != 0
    var displayW = if (rotationSwapped) scaledH else scaledW
    var displayH = if (rotationSwapped) scaledW else scaledH

    // Some TV MediaCodec / IJK decoders report unswapped landscape buffer dimensions
    // (e.g. 1920x1080) for rotated portrait videos even though Bilibili metadata knows
    // the video is portrait (1080x1920 or rotate=1). If the orientations disagree and
    // the swapped ratio matches the hint within 15%, trust the portrait orientation.
    if (hasValidHint && effHintH > effHintW && displayW > displayH) {
        val hintRatio = effHintH.toFloat() / effHintW.toFloat()
        val rawRatio = displayW.toFloat() / displayH.toFloat()
        val relDiff = abs(rawRatio - hintRatio) / hintRatio
        if (relDiff <= 0.15f) {
            val tmp = displayW
            displayW = displayH
            displayH = tmp
        }
    }

    return displayW to displayH
}

internal fun computeDisplayAspectRatio(width: Int, height: Int): Float {
    if (width <= 0 || height <= 0) return 0f
    return width.toFloat() / height.toFloat()
}

internal fun normalizeDashSar(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isBlank()) return null
    val match = DASH_SAR_REGEX.matchEntire(trimmed) ?: return null
    val num = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val den = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return "$num:$den"
}

private val DASH_SAR_REGEX = Regex("^(\\d+)\\s*:\\s*(\\d+)$")
