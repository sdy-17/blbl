package blbl.cat3399.feature.player.engine

import android.view.Surface
import androidx.media3.common.MediaItem
import blbl.cat3399.core.api.video.VideoAudioLoudness
import blbl.cat3399.feature.player.AudioBalanceLevel
import blbl.cat3399.feature.player.Playable

internal data class EngineCapabilities(
    val subtitlesSupported: Boolean,
)

internal sealed interface PlaybackSource {
    data class Vod(
        val playable: Playable,
        val subtitle: MediaItem.SubtitleConfiguration?,
        val durationMs: Long? = null,
        val initialPositionMs: Long? = null,
        val seamlessQualitySwitchEnabled: Boolean = false,
        val audioLoudness: VideoAudioLoudness? = null,
        val resetAudioBalance: Boolean = true,
    ) : PlaybackSource

    data class Live(
        val url: String,
        val resetAudioBalance: Boolean = true,
    ) : PlaybackSource
}

internal interface BlblPlayerEngine {
    val kind: PlayerEngineKind
    val capabilities: EngineCapabilities

    val playbackState: Int
    val isPlaying: Boolean
    var playWhenReady: Boolean

    val duration: Long
    val currentPosition: Long
    val bufferedPosition: Long

    fun setVideoSurface(surface: Surface?)

    fun seekTo(positionMs: Long)

    val playbackSpeed: Float
    fun setPlaybackSpeed(speed: Float)

    fun setAudioBalanceLevel(level: AudioBalanceLevel) {}

    val isSeamlessQualitySource: Boolean
        get() = false

    fun selectVideoQuality(qn: Int): Boolean = false

    var repeatMode: Int

    fun setSource(source: PlaybackSource)
    fun prepare()
    fun play()
    fun pause()
    fun stop()
    fun release()

    fun addListener(listener: Listener)
    fun removeListener(listener: Listener)

    interface Listener {
        fun onPlayerError(error: Throwable) {}

        fun onIsPlayingChanged(isPlaying: Boolean) {}

        fun onPlaybackStateChanged(playbackState: Int) {}

        fun onPositionDiscontinuity(newPositionMs: Long) {}

        fun onVideoSizeChanged(width: Int, height: Int) {}

        fun onVideoTrackChanged(qn: Int, codecid: Int) {}

        fun onRenderedFirstFrame() {}
    }
}
