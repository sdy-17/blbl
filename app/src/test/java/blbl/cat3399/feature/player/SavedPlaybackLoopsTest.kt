package blbl.cat3399.feature.player

import org.junit.Assert.*
import org.junit.Test

class SavedPlaybackLoopsTest {
    @Test
    fun separateProfilesPagesAndNotesUseDifferentKeys() {
        assertNotEquals(SavedLoops.key("alice", 42), SavedLoops.key("bob", 42))
        assertNotEquals(SavedLoops.key("alice", 42), SavedLoops.key("alice", 43))
        assertNotEquals(SavedLoops.key("alice", 42), PlaybackPoints.key("alice", 42))
    }

    @Test
    fun storagePreservesMillisecondsAndCleansDuplicateAndInvalidRows() {
        val range = SavedLoop(510, 1610, "练习 🎵")
        val list = listOf(range, range.copy(name = "重复"), SavedLoop(0, 999), SavedLoop(-1, 1000))
        assertEquals(listOf(range), SavedLoops.read(SavedLoops.encode(list)))
        assertTrue(SavedLoops.read("bad data").isEmpty())
        assertTrue(SavedLoops.read(null).isEmpty())
        assertTrue(SavedLoops.read("""[{"a":-1,"b":5000},null,{},{"a":0,"b":30}]""").isEmpty())
        val text = "🌱".repeat(100)
        val saved = SavedLoops.read(SavedLoops.encode(listOf(range.copy(name = text)))).single()
        assertEquals("🌱".repeat(BookmarkStore.NOTE_LIMIT), saved.name)
    }

    @Test
    fun fullListSupportsRenamingWithoutEvictionOrReordering() {
        val all = (0 until SavedLoops.LIMIT).map { SavedLoop(it * 1000L, it * 1000L + 1500) }
        assertNull(SavedLoops.put(all, SavedLoop(99_000, 105_000)))
        val renamed = requireNotNull(SavedLoops.put(all, all.first().copy(name = "开头")))
        assertEquals("开头", renamed.first().name)
        assertEquals(all.drop(1), renamed.drop(1))
        val removed = renamed - renamed.last()
        assertEquals(SavedLoops.LIMIT, SavedLoops.put(removed, SavedLoop(0, 1000))?.size)
    }

    @Test
    fun invalidRangeAfterDurationChangeKeepsCurrentLoopIntact() {
        val loop = PlaybackLoop()
        assertTrue(loop.restore(SavedLoop(1_005, 4_005), 5_000))
        assertFalse(loop.restore(SavedLoop(0, 5_001), 5_000))
        assertFalse(loop.restore(SavedLoop(1_000, 1_999), 5_000))
        assertFalse(loop.restore(SavedLoop(Long.MIN_VALUE, Long.MAX_VALUE), Long.MAX_VALUE))
        assertEquals(1_005L, loop.startMs)
        assertEquals(4_005L, loop.endMs)
        assertTrue(loop.restore(SavedLoop(0, 1_000), 1_000))
        assertEquals(0L, loop.jumpTarget(1_000, 0, playing = true, scrubbing = false, ended = true))
        assertNull(loop.jumpTarget(1_000, 101, playing = true, scrubbing = false, ended = true))
    }
}
