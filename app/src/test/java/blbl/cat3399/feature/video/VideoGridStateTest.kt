package blbl.cat3399.feature.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoGridStateTest {
    @Test
    fun impossibleDurationDoesNotRequestMorePages() {
        for (minimum in listOf(300, 600)) {
            for (loading in listOf(false, true)) {
                assertEquals(GridAction.CLEAR_DURATION, localGridAction(0, false, FeedDuration.SHORT, minimum, loading))
            }
        }
        assertFalse(FeedDuration.SHORT.conflictsWithMinimum(299))
        assertFalse(FeedDuration.MEDIUM.conflictsWithMinimum(600))
        assertTrue(FeedDuration.MEDIUM.conflictsWithMinimum(1200))
        assertTrue(FeedDuration.LONG.conflictsWithMinimum(3600))
        assertFalse(FeedDuration.FEATURE.conflictsWithMinimum(3600))
        assertFalse(FeedDuration.ANY.conflictsWithMinimum(3600))
    }

    @Test
    fun emptyLocalFilterWaitsForTheNetworkBeforeOfferingManualContinuation() {
        assertEquals(GridAction.NONE, localGridAction(0, false, FeedDuration.LONG, 0, false))
        assertEquals(GridAction.NONE, localGridAction(0, true, FeedDuration.LONG, 0, true))
        assertEquals(GridAction.MORE, GridAction.afterPage(0, 0, end = false, limited = true))
    }

    @Test
    fun removingLastVisibleCardOffersTheCorrectRecovery() {
        assertEquals(GridAction.CLEAR_DURATION, localGridAction(0, true, FeedDuration.LONG, 0, false))
        assertEquals(GridAction.REFRESH, localGridAction(0, true, FeedDuration.ANY, 0, false))
        assertEquals(GridAction.NONE, localGridAction(2, true, FeedDuration.LONG, 0, false))
    }
}
