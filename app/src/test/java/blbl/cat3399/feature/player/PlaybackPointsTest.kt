package blbl.cat3399.feature.player

import blbl.cat3399.feature.search.SharedMedia
import org.junit.Assert.*
import org.junit.Test

class PlaybackPointsTest {
    @Test
    fun bookmarksStayWithTheirProfileAndPart() {
        val key = PlaybackPoints.key("mid:1", 42L)
        assertNotEquals(key, PlaybackPoints.key("mid:2", 42L))
        assertNotEquals(key, PlaybackPoints.key("mid:1", 43L))
        assertNotEquals(key, PlaybackPoints.key("guest", 42L))
    }

    @Test
    fun bookmarkDecodingRejectsInvalidDuplicateAndOutOfBoundsTimes() {
        assertEquals(listOf(0L, 15000L), PlaybackPoints.read("15000,0,15000,-1,error,20000", 20000))
        assertEquals(listOf(15000L), PlaybackPoints.read("15000", null))
        assertTrue(PlaybackPoints.read(null, 1000L).isEmpty())
        assertEquals(50, PlaybackPoints.read((0..500).joinToString(","), null).size)
    }

    @Test
    fun mobileLinkRoundTripsThroughVideoInput() {
        val url = PlaybackPoints.shareUrl("BV1xx411c7mD", null, 3, 75123)
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD?p=3&t=75", url)
        assertEquals(SharedMedia.Video("BV1xx411c7mD", 3, 75), SharedMedia.parse(requireNotNull(url)))
    }

    @Test
    fun shareUsesEpisodeWhenAvailableAndNeverGuessesAnUnknownPart() {
        assertEquals("https://www.bilibili.com/bangumi/play/ep22?t=0", PlaybackPoints.shareUrl("", 22, null, -1))
        assertNull(PlaybackPoints.shareUrl("BV1xx411c7mD", null, null, 0))
        assertNull(PlaybackPoints.shareUrl("BV?...#bad", null, 1, 0))
    }
}
