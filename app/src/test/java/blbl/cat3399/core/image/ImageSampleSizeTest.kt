package blbl.cat3399.core.image

import blbl.cat3399.core.prefs.PerformanceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageSampleSizeTest {
    @Test fun keepsThumbnailsAndBoundsTallOrLargeImages() {
        val limit = 1_048_576L
        assertEquals(1, imageSampleSize(480, 270, limit))
        assertEquals(4, imageSampleSize(4096, 4096, limit))
        assertEquals(8, imageSampleSize(4097, 4097, limit))
        assertEquals(8, imageSampleSize(30, 20_000, limit))
        assertTrue(imageSampleSize(Int.MAX_VALUE, Int.MAX_VALUE, limit) > 1)
    }

    @Test fun cacheBudgetsFollowHeapAndProfile() {
        val mib = 1024L * 1024L
        val low = 64 * mib
        val high = 512 * mib
        assertTrue(PerformanceProfile.DETAILED.danmakuPoolLimit(low) <= low / 8)
        assertTrue(PerformanceProfile.DETAILED.imagePixelLimit(low) * 4 <= low / 12)
        assertEquals(50 * mib, PerformanceProfile.DETAILED.danmakuPoolLimit(high))
        assertTrue(PerformanceProfile.SMOOTH.imagePixelLimit(high) < PerformanceProfile.BALANCED.imagePixelLimit(high))
        assertTrue(PerformanceProfile.BALANCED.imagePixelLimit(high) < PerformanceProfile.DETAILED.imagePixelLimit(high))
    }
}
