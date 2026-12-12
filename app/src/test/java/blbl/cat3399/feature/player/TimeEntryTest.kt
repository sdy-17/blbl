package blbl.cat3399.feature.player

import org.junit.Assert.*
import org.junit.Test

class TimeEntryTest {
    private fun entry(digits: String) = TimeEntry().apply { digits.forEach { append(it - '0') } }

    @Test fun rightAlignedMinutesAndHours() {
        assertEquals("00:01:25", entry("125").display())
        assertEquals(85_000L, entry("125").targetMs())
        assertEquals(3_723_000L, entry("10203").targetMs())
        assertEquals(359_999_000L, entry("995959").targetMs())
    }

    @Test fun editingPreservesLeadingZerosAndDoesNotWrap() {
        val time = entry("000105")
        assertFalse(time.append(9))
        assertEquals(65_000L, time.targetMs())
        time.undo()
        assertEquals(10_000L, time.targetMs())
        assertTrue(time.append(0))
        assertEquals(60_000L, time.targetMs())
        time.clear()
        time.undo()
        assertNull(time.targetMs())
        assertFalse(time.append(-1))
        assertFalse(time.append(10))
    }

    @Test fun malformedMinutesOrSecondsCannotJump() {
        for (bad in listOf("", "60", "960", "6000", "006100", "100060")) {
            assertNull(entry(bad).targetMs())
            assertNotNull(entry(bad).error(3_600_000))
        }
    }

    @Test fun exactEndIsNotPlayableAndZeroRequiresExplicitInput() {
        assertNotNull(entry("").error(1000))
        assertNull(entry("0").error(1000))
        assertNotNull(entry("1").error(1000))
        assertNotNull(entry("1").error(0))
        assertNull(entry("1").error(1001))
    }
}
