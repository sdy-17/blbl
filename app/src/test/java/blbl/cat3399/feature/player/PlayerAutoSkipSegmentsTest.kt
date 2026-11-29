package blbl.cat3399.feature.player

import blbl.cat3399.core.api.SponsorBlockCategories
import blbl.cat3399.core.api.SponsorBlockApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerAutoSkipSegmentsTest {
    @Test
    fun skipNearEndNeverSeeksBackward() {
        assertNull(autoSkipForwardTargetMs(9_800, 10_200, 10_000))
        assertNull(autoSkipForwardTargetMs(9_500, 10_000, 10_000))
        assertEquals(9_500L, autoSkipForwardTargetMs(8_000, 10_200, 10_000))
        assertEquals(9_000L, autoSkipForwardTargetMs(8_000, 9_000, null))
    }

    @Test
    fun highlightsAreDistinctPlayablePointsInTimeOrder() {
        val poi = segment("poi", "poi_highlight", "poi")
        val points = listOf(poi.copy(startMs = 3_000), poi, poi, poi.copy(startMs = -1),
            poi.copy(startMs = 10_000), segment("sponsor", "sponsor").copy(startMs = 500))
        assertEquals(listOf(1_000L, 3_000L), highlightPositionsMs(points, 10_000))
        assertEquals(listOf(1_000L, 3_000L, 10_000L), highlightPositionsMs(points, null))
    }

    @Test
    fun onlyUseSegmentsFromCurrentPartOrLegacyResponsesWithoutCids() {
        val first = SponsorBlockApi.Segment(1, 100, 500, "sponsor", null, "skip")
        val second = first.copy(cid = 2)
        val legacy = first.copy(cid = null)
        assertEquals(emptyList<SponsorBlockApi.Segment>(), SponsorBlockApi.pickSegmentsForCid(listOf(first), 2))
        assertEquals(emptyList<SponsorBlockApi.Segment>(), SponsorBlockApi.pickSegmentsForCid(listOf(first, legacy), 2))
        assertEquals(listOf(second), SponsorBlockApi.pickSegmentsForCid(listOf(first, second, legacy), 2))
        assertEquals(listOf(legacy), SponsorBlockApi.pickSegmentsForCid(listOf(legacy), 2))
    }

    @Test
    fun filterAutoSkipSegments_should_keep_only_selected_auto_skip_categories() {
        val segments =
            listOf(
                segment(id = "sponsor", category = "sponsor"),
                segment(id = "intro", category = "intro"),
                segment(id = "legacy_filler", category = "padding"),
            )

        val filtered =
            filterAutoSkipSegments(
                segments,
                listOf(SponsorBlockCategories.INTRO, SponsorBlockCategories.FILLER),
            )

        assertEquals(listOf("intro", "legacy_filler"), filtered.map { it.id })
    }

    @Test
    fun filterAutoSkipSegments_should_keep_poi_markers_even_when_not_selectable() {
        val poi = segment(id = "poi", category = "poi_highlight", actionType = "poi")

        val filtered = filterAutoSkipSegments(listOf(poi), listOf(SponsorBlockCategories.SPONSOR))

        assertEquals(listOf(poi), filtered)
    }

    private fun segment(
        id: String,
        category: String,
        actionType: String = "skip",
    ) =
        SkipSegment(
            id = id,
            startMs = 1_000L,
            endMs = 2_000L,
            category = category,
            source = "test",
            actionType = actionType,
        )
}
