package blbl.cat3399.feature.player.engine

import blbl.cat3399.core.api.video.VideoMediaRequestProfile
import blbl.cat3399.feature.player.DashAudioKind
import blbl.cat3399.feature.player.DashSegmentBase
import blbl.cat3399.feature.player.DashTrackInfo
import blbl.cat3399.feature.player.Playable
import blbl.cat3399.feature.player.PlaybackConstraints
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

@OptIn(ExperimentalCoroutinesApi::class)
class DashPlaybackCatalogResolverTest {
    @Test
    fun parseSegmentBase_shouldDeriveInitializationAndSidxRanges() {
        val bytes = box("ftyp", 24) + box("moov", 32) + box("sidx", 44)

        val result = DashPlaybackCatalogResolver.parseSegmentBase(bytes)

        assertEquals("0-55", result?.initialization)
        assertEquals("56-99", result?.indexRange)
    }

    @Test
    fun parseSegmentBase_shouldRejectTruncatedSidx() {
        val complete = box("ftyp", 24) + box("sidx", 44)

        assertNull(DashPlaybackCatalogResolver.parseSegmentBase(complete.copyOf(40)))
    }

    private val trackInfo = DashTrackInfo("video/mp4", null, null, null, null, null, null)
    private val app = VideoMediaRequestProfile.APP
    private val index = DashSegmentBase("0-99", "100-199")

    private fun track(name: String, qn: Int, codecid: Int) =
        Playable.DashVideoRepresentation(name, listOf(name), app, trackInfo, qn, codecid, false)

    private val dash = Playable.Dash(
        videoUrl = "current", audioUrl = "audio",
        videoUrlCandidates = listOf("current"), audioUrlCandidates = listOf("audio"),
        videoMediaRequestProfile = app, audioMediaRequestProfile = app,
        videoTrackInfo = trackInfo, audioTrackInfo = trackInfo.copy(mimeType = "audio/mp4"),
        qn = 120, codecid = 7, audioId = 30280, audioKind = DashAudioKind.NORMAL, isDolbyVision = false,
        videoRepresentations = listOf(
            track("slow", 80, 7), track("other", 120, 12), track("current", 120, 7),
        ),
    )

    @Test fun missingIndicesDoNotWaitForSlowAlternative() = runTest {
        val requests = mutableListOf<String>()
        val result = DashPlaybackCatalogResolver.resolveIndexes(dash, includeAlternatives = true) { urls, _ ->
            requests += urls.first()
            delay(if (urls.first() == "slow") 3_000L else 40L)
            index
        }
        assertEquals(listOf("current", "audio"), requests.take(2))
        assertEquals(index, result.videoTrackInfo.segmentBase)
        assertEquals(index, result.audioTrackInfo.segmentBase)
        assertNull(result.videoRepresentations.first().videoTrackInfo.segmentBase)
        assertEquals(index, result.videoRepresentations[1].videoTrackInfo.segmentBase)
        assertTrue(testScheduler.currentTime < 500L)
    }

    @Test fun selectedOnlyPathSkipsUnusedTracksAndTerminatesOnTimeout() = runTest {
        val requests = mutableListOf<String>()
        val result = DashPlaybackCatalogResolver.resolveIndexes(dash, includeAlternatives = false) { urls, _ ->
            requests += urls.first()
            delay(3_000)
            index
        }
        assertEquals(listOf("current", "audio"), requests)
        assertNull(result.videoTrackInfo.segmentBase)
        assertTrue(testScheduler.currentTime < 1_000L)
    }

    @Test fun decoderFallbackSkipsFailedCodecAndCannotEscalateResolution() {
        val first = requireNotNull(PlaybackConstraints().afterVideoFailure(dash))
        assertFalse(first.permitsVideo(120, 7, false))
        assertTrue(first.permitsVideo(120, 12, false))
        assertFalse(first.permitsVideo(127, 12, false))
        val second = requireNotNull(first.afterVideoFailure(dash.copy(codecid = 12)))
        assertFalse(second.permitsVideo(120, 12, false))
        assertTrue(second.permitsVideo(80, 7, false))
        assertNull(second.afterVideoFailure(dash.copy(qn = 80)))
        assertNull(first.afterVideoFailure(dash))
    }

    private fun box(type: String, size: Int): ByteArray {
        require(type.length == 4)
        require(size >= 8)
        return ByteArray(size).also { bytes ->
            ByteBuffer.wrap(bytes).putInt(size).put(type.toByteArray(Charsets.US_ASCII))
        }
    }
}
