package blbl.cat3399.feature.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedLiveRoomsTest {
    private val one = SavedLiveRoom(1, "一", "标题")
    private val two = SavedLiveRoom(2, "二")
    private val three = SavedLiveRoom(3, "三")

    @Test fun typedNumbersRejectInvalidAndOverflowingIds() {
        assertEquals(345L, SavedLiveRoom.parseId(" 00345 "))
        listOf("", "0", "-1", "+1", "1 2", "1.2", "1e3", "9223372036854775808").forEach {
            assertNull(SavedLiveRoom.parseId(it))
        }
        assertSame(SavedLiveRooms.EMPTY, SavedLiveRooms.EMPTY.add(SavedLiveRoom(0)))
    }

    @Test fun duplicatesDoNotMoveExistingRoomsAndPinsStayAheadOfNewRooms() {
        val first = SavedLiveRooms.EMPTY.add(one).add(two)
        val saved = first.pin(1, true).add(three)
        assertEquals(listOf(1L, 3L, 2L), saved.rooms.map { it.id })
        assertSame(saved, saved.add(one.copy(title = "不能改变顺序")))
        assertSame(saved, saved.pin(1, true))
        val both = saved.pin(2, true)
        assertEquals(listOf(2L, 1L, 3L), both.rooms.map { it.id })
        val unpinned = both.pin(2, false)
        assertEquals(listOf(1L, 2L, 3L), unpinned.rooms.map { it.id })
        assertFalse(unpinned.rooms[1].pinned)
        assertEquals(listOf(two, three), unpinned.remove(1).rooms)
        assertEquals(listOf(two, one), first.rooms)
    }

    @Test fun shortAndRealRoomNumbersMergeWithoutLosingPriorityOrLabels() {
        val pinnedShort = SavedLiveRooms.EMPTY.add(one).add(SavedLiveRoom(77)).add(two).pin(77, true)
        val resolved = pinnedShort.resolve(77, SavedLiveRoom(1, title = "今天的直播"))
        assertEquals(listOf(one.copy(pinned = true, title = "今天的直播"), two), resolved.rooms)
        assertSame(resolved, resolved.resolve(77, SavedLiveRoom(1)))
        val pinnedReal = SavedLiveRooms.EMPTY.add(one).add(SavedLiveRoom(77)).pin(1, true)
        assertEquals(listOf(one.copy(pinned = true)), pinnedReal.resolve(77, SavedLiveRoom(1)).rooms)
        assertSame(resolved, resolved.resolve(35, three))
        assertSame(resolved, resolved.resolve(0, SavedLiveRoom(0)))
    }

    @Test fun savedRoomsRoundTripWithLargeNumbersAndMultilingualLabels() {
        val special = SavedLiveRoom(Long.MAX_VALUE, "月光 · α", "🎧\n\"直播\"")
        val source = SavedLiveRooms.EMPTY.add(special).add(one).pin(special.id, true)
        val restored = SavedLiveRooms.decode(source.encode())
        assertEquals(source.rooms, restored.rooms)
        assertTrue(SavedLiveRooms.decode("not-json").rooms.isEmpty())
        val partial = SavedLiveRooms.decode("""[{}, ["0"], ["1","一"], ["1"], ["2","二","",true]]""")
        assertEquals(listOf(two.copy(pinned = true), SavedLiveRoom(1, "一")), partial.rooms)
    }

    @Test fun guestChannelKeysWrapInDisplayedOrderAndIgnoreTheOnlyCurrentRoom() {
        val saved = SavedLiveRooms.EMPTY.add(one).add(two).add(three).pin(1, true)
        assertNull(SavedLiveRooms.EMPTY.adjacent(5, 1))
        assertNull(SavedLiveRooms.EMPTY.add(one).adjacent(1, -1))
        assertNull(saved.adjacent(1, 0))
        assertEquals(1L, saved.adjacent(99, 1)?.id)
        assertEquals(2L, saved.adjacent(99, -1)?.id)
        assertEquals(3L, saved.adjacent(1, 1)?.id)
        assertEquals(2L, saved.adjacent(1, -1)?.id)
        assertEquals(1L, saved.adjacent(2, 1)?.id)
    }

    @Test fun localChangesAreIsolatedAndAStalePopupCannotWriteToAnotherProfile() {
        val storage = mutableMapOf<String, String>()
        var profile = "guest"
        fun open() = LiveRoomStore(profile, { profile }, storage::get) { key, value -> storage[key] = value }
        val guest = open()
        assertTrue(guest.edit { it.add(one) })
        profile = "mid:21"
        val signedIn = open()
        assertTrue(signedIn.read().rooms.isEmpty())
        assertFalse(guest.edit { it.add(three) })
        assertTrue(guest.read().rooms.isEmpty())
        assertTrue(signedIn.edit { it.add(two) })
        profile = "mid:22"
        assertTrue(open().read().rooms.isEmpty())
        assertFalse(signedIn.edit { it.remove(2) })
        profile = "guest"
        assertEquals(listOf(one), open().read().rooms)
        profile = "mid:21"
        assertEquals(listOf(two), open().read().rooms)
        assertEquals(2, storage.size)
    }

    @Test fun editsReadTheLatestSnapshotAndMetadataCannotUndoRemoval() {
        val storage = mutableMapOf<String, String>()
        fun open() = LiveRoomStore("guest", { "guest" }, storage::get) { key, value -> storage[key] = value }
        val player = open()
        val grid = open()
        player.edit { it.add(one) }
        grid.edit { it.add(two) }
        assertEquals(listOf(two, one), player.read().rooms)
        grid.edit { it.remove(1) }
        assertFalse(player.edit { it.resolve(1, one) })
        assertEquals(listOf(two), player.read().rooms)
    }
}
