package blbl.cat3399.feature.player

import blbl.cat3399.core.api.video.VideoTrack
import blbl.cat3399.core.api.video.VideoTrackInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerVideoSelectionTest {
    private val av1 = VideoTrack(
        120, 13, listOf("test"), VideoTrackInfo(null, null, 100L, 3840, 2160, "60", null), false,
    )
    private val hevc = av1.copy(codecid = 12)
    private val tracks = listOf(av1, hevc)

    @Test fun uhdPrefersSupportedHardwareOverCodecPreference() {
        assertEquals(hevc, pickDashVideo(tracks, 13) { it == hevc })
    }

    @Test fun codecPreferenceBreaksTiesAndHandlesMissingCapabilities() {
        assertEquals(av1, pickDashVideo(tracks, 13) { true })
        assertEquals(av1, pickDashVideo(tracks, 13) { false })
    }

    @Test fun fullHdKeepsPreferenceWithoutQueryingCodecs() {
        val fullHd = tracks.map { it.copy(qn = 80, info = it.info.copy(width = 1920, height = 1080)) }
        assertEquals(fullHd.first(), pickDashVideo(fullHd, 13) { error("unexpected hardware query") })
    }
}
