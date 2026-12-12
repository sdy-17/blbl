package blbl.cat3399.feature.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackOwnershipTest {
    @Test fun metadataAloneAndPausedStartsNeverOverwriteExistingHistory() {
        val gate = PlaybackProgressGate()
        gate.reset("alice")
        gate.playing(11)
        assertFalse(gate.canReport(11, "alice"))
        gate.installed(11)
        assertFalse(gate.canReport(11, "alice"))
        gate.playing(11)
        assertTrue(gate.canReport(11, "alice"))
        assertFalse(gate.canReport(11, "bob"))
        assertFalse(gate.canReport(12, "alice"))
    }

    @Test fun switchingVideosDisarmsReportingEvenIfPreviousEngineFiresLate() {
        val gate = PlaybackProgressGate()
        gate.reset("alice")
        gate.installed(11)
        gate.playing(11)
        gate.reset("alice")
        gate.playing(11)
        assertFalse(gate.canReport(11, "alice"))
        assertFalse(gate.canReport(12, "alice"))
        gate.installed(12)
        gate.playing(11)
        assertFalse(gate.canReport(12, "alice"))
        gate.playing(12)
        assertTrue(gate.canReport(12, "alice"))
    }

    private fun queue() = PlayerPlaylistStore.put(
        listOf(PlayerPlaylistItem("BV2"), PlayerPlaylistItem("BV1")), 0,
        source = blbl.cat3399.feature.video.HomePicks.SOURCE,
    )

    @Test fun returningToDetailKeepsTheQueueUntilItsLastOwnerExits() {
        val key = queue()
        val detail = PlayerPlaylistStore.acquire(key)
        assertNotNull(detail)
        assertSame(detail, PlayerPlaylistStore.acquire(key))
        PlayerPlaylistStore.updateIndex(key, 1)
        PlayerPlaylistStore.release(key, transferring = false)
        val replay = PlayerPlaylistStore.acquire(key)!!
        assertEquals("BV1", replay.items[replay.index].bvid)
        PlayerPlaylistStore.release(key, transferring = false)
        PlayerPlaylistStore.release(key, transferring = false)
        assertNull(PlayerPlaylistStore.acquire(key))
    }

    @Test fun replacingThePlayerSurvivesEitherOrderOfLifecycleCallbacks() {
        for (replaceFirst in listOf(true, false)) {
            val key = queue()
            val old = PlayerPlaylistStore.acquire(key)
            if (replaceFirst) assertSame(old, PlayerPlaylistStore.acquire(key))
            PlayerPlaylistStore.release(key, transferring = true)
            if (!replaceFirst) assertSame(old, PlayerPlaylistStore.acquire(key))
            PlayerPlaylistStore.release(key, transferring = false)
            assertNull(PlayerPlaylistStore.acquire(key))
        }
    }
}
