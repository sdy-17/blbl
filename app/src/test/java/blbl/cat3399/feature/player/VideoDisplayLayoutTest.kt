package blbl.cat3399.feature.player

import blbl.cat3399.core.api.video.VideoMediaRequestProfile
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.feature.player.engine.DashMpdGenerator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDisplayLayoutTest {
    @Test
    fun portraitDimensionDetectsDirectAndRotatedPortrait() {
        assertTrue(VideoCard.isPortraitDimension(1080, 1920, rotate = 0))
        assertTrue(VideoCard.isPortraitDimension(1920, 1080, rotate = 1))
        assertTrue(VideoCard.isPortraitDimension(1920, 1080, rotate = 90))
        assertFalse(VideoCard.isPortraitDimension(1920, 1080, rotate = 0))
        assertFalse(VideoCard.isPortraitDimension(1080, 1080, rotate = 0))
        assertFalse(VideoCard.isPortraitDimension(0, 1920, rotate = 0))
    }

    @Test
    fun portraitDimensionJsonHandlesNestedAndFlatObjects() {
        val nested = JSONObject().put("dimension", JSONObject().put("width", 1080).put("height", 1920).put("rotate", 0))
        val rotated = JSONObject().put("width", 1920).put("height", 1080).put("rotate", 1)
        val landscape = JSONObject().put("dimension", JSONObject().put("width", 1920).put("height", 1080).put("rotate", 0))

        assertTrue(VideoCard.isPortraitDimensionJson(nested))
        assertTrue(VideoCard.isPortraitDimensionJson(rotated))
        assertFalse(VideoCard.isPortraitDimensionJson(landscape))
        assertFalse(VideoCard.isPortraitDimensionJson(null))
    }

    @Test
    fun resolveEffectiveVideoDimensionsHandlesSarRotationAndPortraitHint() {
        assertEquals(
            1080 to 1920,
            resolveEffectiveVideoDimensions(width = 1920, height = 1080, unappliedRotationDegrees = 90),
        )
        assertEquals(
            1080 to 1920,
            resolveEffectiveVideoDimensions(
                width = 1920,
                height = 1080,
                hintWidth = 1080,
                hintHeight = 1920,
                hintRotate = 0,
            ),
        )
        assertEquals(
            1080 to 1920,
            resolveEffectiveVideoDimensions(
                width = 1920,
                height = 1080,
                hintWidth = 1920,
                hintHeight = 1080,
                hintRotate = 1,
            ),
        )
        assertEquals(
            810 to 1440,
            resolveEffectiveVideoDimensions(width = 1080, height = 1440, pixelWidthHeightRatio = 0.75f),
        )
        assertEquals(
            1080 to 1920,
            resolveEffectiveVideoDimensions(width = 0, height = 0, hintWidth = 1080, hintHeight = 1920),
        )
    }

    @Test
    fun normalizeDashSarAndMpdEmission() {
        assertEquals("1:1", normalizeDashSar("1:1"))
        assertEquals("3:4", normalizeDashSar(" 3 : 4 "))
        assertNull(normalizeDashSar("0:1"))
        assertNull(normalizeDashSar("invalid"))

        val dash =
            Playable.Dash(
                videoUrl = "https://example.com/v.m4s",
                audioUrl = "https://example.com/a.m4s",
                videoUrlCandidates = listOf("https://example.com/v.m4s"),
                audioUrlCandidates = listOf("https://example.com/a.m4s"),
                videoMediaRequestProfile = VideoMediaRequestProfile.WEB,
                audioMediaRequestProfile = VideoMediaRequestProfile.WEB,
                videoTrackInfo =
                    DashTrackInfo(
                        mimeType = "video/mp4",
                        codecs = "avc1.640028",
                        bandwidth = 2_000_000L,
                        width = 1080,
                        height = 1920,
                        frameRate = "30",
                        segmentBase = DashSegmentBase("0-999", "1000-1999"),
                        sar = "3:4",
                    ),
                audioTrackInfo =
                    DashTrackInfo(
                        mimeType = "audio/mp4",
                        codecs = "mp4a.40.2",
                        bandwidth = 128_000L,
                        width = null,
                        height = null,
                        frameRate = null,
                        segmentBase = DashSegmentBase("0-500", "501-999"),
                    ),
                qn = 80,
                codecid = 7,
                audioId = 30280,
                audioKind = DashAudioKind.NORMAL,
                isDolbyVision = false,
            )
        val mpd = DashMpdGenerator.buildOnDemandMpd(dash, durationMs = 60_000L)
        assertTrue(mpd.contains("width=\"1080\" height=\"1920\""))
        assertTrue(mpd.contains("sar=\"3:4\""))
    }
}
