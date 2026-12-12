package blbl.cat3399.feature.player

import org.junit.Assert.*
import org.junit.Test

class BookmarkStoreTest {
    @Test fun notesStayWithOneTimestampAndPart() {
        fun key(profile: String = "guest", cid: Long = 2, ms: Long = 3000) =
            BookmarkStore.noteKey(PlaybackPoints.key(profile, cid), ms)
        assertEquals(4, setOf(key(), key("mid:11"), key(cid = 3), key(ms = 4000)).size)
        assertNotEquals(PlaybackPoints.key("guest", 2), key())
    }

    @Test fun normalizesSubtitleWhitespaceAndKeepsPunctuation() {
        assertEquals("甲，乙 丙 🎞", BookmarkStore.shortNote(" 甲，乙 \r\n丙\t\u0000🎞  "))
        assertEquals("", BookmarkStore.shortNote(" \n \u3000"))
    }

    @Test fun usesWholeCodePointsForLabels() {
        val allowed = "文".repeat(47) + "🎬"
        assertEquals(allowed, BookmarkStore.shortNote(allowed + "新"))
        assertEquals("🎬".repeat(48), BookmarkStore.shortNote("🎬".repeat(72)))
    }

    @Test fun duplicateAndFullBookmarksCannotOverwriteNotes() {
        assertNotNull(BookmarkStore.problem(listOf(1000), 1000, null))
        assertNotNull(BookmarkStore.problem(List(50) { it * 1000L }, 60000, null))
        assertNull(BookmarkStore.problem(List(49) { it * 1000L }, 60000, null))
    }

    @Test fun rechecksDurationBeforeWriting() {
        assertNotNull(BookmarkStore.problem(emptyList(), -1, 1000))
        assertNotNull(BookmarkStore.problem(emptyList(), 1000, 1000))
        assertNull(BookmarkStore.problem(emptyList(), 1000, 1001))
        assertNull(BookmarkStore.problem(emptyList(), 0, null))
    }
}
