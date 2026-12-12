package blbl.cat3399.feature.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PgcPagingKeyTest {
    @Test fun recommendationCursorMustAdvanceWithoutWrappingToPageOne() {
        val visited = setOf(PgcPagingKey(), PgcPagingKey("part-a"), PgcPagingKey("part-b"))
        for (cursor in listOf(null, " ", "null", "0", "part-a", "part-b")) {
            assertFalse(PgcPagingKey(cursor).canContinue(true, visited))
        }
        assertTrue(PgcPagingKey("part-c").canContinue(true, visited))
        assertFalse(PgcPagingKey("part-c").canContinue(false, visited))
    }

    @Test fun numberedSearchPagesNeedNoCursorButStillStopOnRepetitionOrEnd() {
        val visited = setOf(PgcPagingKey(), PgcPagingKey(page = 2))
        assertTrue(PgcPagingKey(page = 3).canContinue(true, visited))
        assertFalse(PgcPagingKey(page = 2).canContinue(true, visited))
        assertFalse(PgcPagingKey(page = 3).canContinue(false, visited))
    }
}
