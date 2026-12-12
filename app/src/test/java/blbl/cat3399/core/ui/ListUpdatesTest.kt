package blbl.cat3399.core.ui

import org.junit.Assert.*
import org.junit.Test

class ListUpdatesTest {
    @Test
    fun rangeUpdatesOnlyTouchAdjacentChanges() {
        assertEquals(listOf(0..0, 2..3, 6..6), changedRanges("1234567".toList(), "A2BC56D".toList()))
        assertTrue(changedRanges(listOf(1, 2), listOf(1, 2)).isEmpty())
        assertEquals(listOf(0..2), changedRanges(listOf(1, 2, 3), listOf(3, 4, 5)))
    }

    @Test
    fun stableIdsSeparateJavaStringHashCollisions() {
        val a = "bvid:BV1Aa411c7mD"
        val b = "bvid:BV1BB411c7mD"
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a.stableRowId(), b.stableRowId())
        assertEquals(a.stableRowId(), a.stableRowId())
    }
}
