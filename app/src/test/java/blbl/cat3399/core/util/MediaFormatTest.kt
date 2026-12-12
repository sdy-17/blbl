package blbl.cat3399.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaFormatTest {
    @Test
    fun hoursAndMinutesAreConsistentAcrossPlaybackAndCards() {
        assertEquals("00:00", Format.duration(-1))
        assertEquals("0:00", Format.clock(-1))
        assertEquals("00:09", Format.duration(9))
        assertEquals("9:08", Format.clock(548))
        assertEquals("59:59", Format.clock(3599))
        assertEquals("1:00:00", Format.duration(3600))
        assertEquals("101:00:01", Format.clock(363601L))
    }

    @Test
    fun unitRolloverNeverDisplaysTenThousandWan() {
        assertEquals("-", Format.count(null))
        assertEquals("9999", Format.count(9999))
        assertEquals("1.0万", Format.count(10000))
        assertEquals("1.1万", Format.count(10500))
        assertEquals("9999.9万", Format.count(99999499))
        assertEquals("1.0亿", Format.count(99999500))
        assertEquals("1.0亿", Format.count(100000000))
        assertEquals("92233720368.5亿", Format.count(Long.MAX_VALUE))
    }
}
