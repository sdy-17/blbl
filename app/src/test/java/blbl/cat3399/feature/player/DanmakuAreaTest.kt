package blbl.cat3399.feature.player

import blbl.cat3399.core.prefs.AppPrefs
import blbl.cat3399.feature.player.danmaku.twoRowLaneCount
import org.junit.Assert.assertEquals
import org.junit.Test

class DanmakuAreaTest {
    @Test
    fun newChoicesSurviveRestore() {
        val choices = AppPrefs.DANMAKU_AREA_OPTIONS.associateWith(::areaText)
        assertEquals("两行", choices[AppPrefs.DANMAKU_AREA_TWO_ROWS])
        assertEquals("15%", choices[0.15f])
        for (value in choices.keys) {
            assertEquals(value, AppPrefs.normalizeLegacyDanmakuAreaCompat(value), 0f)
        }
    }

    @Test
    fun twoRowsRespectAvailableSpaceAndFontSize() {
        assertEquals(2, twoRowLaneCount(2160, 48f, 60f))
        assertEquals(2, twoRowLaneCount(108, 48f, 60f))
        assertEquals(1, twoRowLaneCount(107, 48f, 60f))
        assertEquals(0, twoRowLaneCount(47, 48f, 60f))
    }
}
