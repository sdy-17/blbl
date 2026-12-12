@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package blbl.cat3399.feature.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import blbl.cat3399.core.api.video.VideoTrack

internal fun pickDashVideo(
    candidates: List<VideoTrack>,
    preferredCodecId: Int,
    hardwareSupports: (VideoTrack) -> Boolean,
): VideoTrack? {
    if (candidates.size <= 1) return candidates.firstOrNull()
    // The caller has already selected a quality tier.
    val hardwareTracks = candidates.filter { track ->
        val width = track.info.width ?: 0
        val height = track.info.height ?: 0
        val isUhd = track.qn == 120 || maxOf(width, height) >= 3840 || minOf(width, height) >= 2160
        isUhd && hardwareSupports(track)
    }
    return hardwareTracks.ifEmpty { candidates }.maxWithOrNull(
        compareBy<VideoTrack> { qnRank(it.qn) }
            .thenBy { it.codecid == preferredCodecId }
            .thenBy { it.info.bandwidth ?: 0L },
    )
}

internal fun supportsHardwareVideo(track: VideoTrack): Boolean {
    val info = track.info
    val codecs = info.codecs
    val mime = MimeTypes.getMediaMimeType(codecs) ?: when (track.codecid) {
        7 -> MimeTypes.VIDEO_H264
        12 -> MimeTypes.VIDEO_H265
        13 -> MimeTypes.VIDEO_AV1
        else -> return false
    }
    val width = info.width?.takeIf { it > 0 } ?: return false
    val height = info.height?.takeIf { it > 0 } ?: return false
    val rate = info.frameRate.orEmpty().split('/', limit = 2)
    val numerator = rate.first().toFloatOrNull()
    val denominator = rate.getOrNull(1)?.toFloatOrNull() ?: 1f
    val fps = numerator?.div(denominator)?.takeIf { it.isFinite() && it > 0 }
    val format = Format.Builder().setSampleMimeType(mime).setCodecs(codecs)
        .setWidth(width).setHeight(height).setFrameRate(fps ?: Format.NO_VALUE.toFloat())
        .build()
    return try {
        MediaCodecUtil.getDecoderInfos(mime, false, false).any {
            it.hardwareAccelerated && it.isFormatSupported(format)
        }
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        false
    } catch (_: RuntimeException) {
        // Some vendor codecs throw when queried about an unfamiliar format.
        false
    }
}
