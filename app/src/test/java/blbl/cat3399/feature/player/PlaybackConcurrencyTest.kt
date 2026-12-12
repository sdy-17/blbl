package blbl.cat3399.feature.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackConcurrencyTest {
    @Test fun replacingAnUncooperativeRequestCannotCommitAnOlderStream() = runTest {
        val reload = StreamReloadCoordinator()
        val committed = mutableListOf<String>()
        reload.replace(this) {
            withContext(NonCancellable) { delay(1_000) }
            if (isActive) committed += "old"
        }
        runCurrent()
        assertTrue(reload.isRunning)
        reload.replace(this) { committed += "latest" }
        advanceUntilIdle()
        assertEquals(listOf("latest"), committed)
        reload.replace(this) {
            delay(100)
            committed += "after episode change"
        }
        runCurrent()
        reload.cancel()
        assertFalse(reload.isRunning)
        advanceUntilIdle()
        assertEquals(listOf("latest"), committed)
    }

    @Test fun currentSegmentCommitsBeforePrefetchAndTicksDoNotRestartNetwork() = runTest {
        val loader = DanmakuSegmentLoader()
        val started = mutableListOf<Int>()
        val committed = mutableListOf<Int>()
        fun request(segments: List<Int>) {
            loader.request(this, segments, fetch = {
                started += it
                if (it > 1) delay(1_000)
                emptyList()
            }, commit = { segment, _ -> committed += segment })
        }
        request(listOf(1, 2, 3))
        runCurrent()
        assertEquals(listOf(1), committed)
        request(listOf(2, 3, 4))
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 3, 4), started)
        assertEquals(started, committed)
    }

    @Test fun seekingReplacesOldWindowAndFailedSegmentCanBeRetried() = runTest {
        val loader = DanmakuSegmentLoader()
        val committed = mutableListOf<Int>()
        loader.request(this, listOf(1, 2), fetch = {
            withContext(NonCancellable) { delay(2_000) }
            emptyList()
        }, commit = { segment, _ -> committed += segment })
        runCurrent()
        loader.request(this, listOf(8, 9), fetch = { if (it == 8) null else emptyList() },
            commit = { segment, _ -> committed += segment })
        advanceUntilIdle()
        assertEquals(listOf(9), committed)
        loader.request(this, listOf(8), fetch = { emptyList() }, commit = { segment, _ -> committed += segment })
        advanceUntilIdle()
        assertEquals(listOf(9, 8), committed)
    }

    @Test fun playlistIdentityUsesEpisodeAndPartBeforeTheArchive() {
        val episodes = listOf(
            PlayerPlaylistItem("BV1", aid = 5, cid = 51, epId = 1),
            PlayerPlaylistItem("BV1", aid = 5, cid = 52, epId = 2),
        )
        assertEquals(1, pickPlaylistIndexForCurrentMedia(episodes, "BV1", 5, 52, 2))
        assertEquals(1, pickPlaylistIndexForCurrentMedia(episodes, "BV1", 5, 52))
        assertEquals(1, pickPlaylistIndexForCurrentMedia(episodes, "BV1", 5, null, 2))
        assertEquals(-1, pickPlaylistIndexForCurrentMedia(episodes, "BV1", 5, 53))
        assertEquals(-1, pickPlaylistIndexForCurrentMedia(episodes, "BV1", 5, 52, 3))
        assertEquals(-1, pickPlaylistIndexForCurrentMedia(episodes, "BV2", 6, 63))
        assertEquals(0, pickPlaylistIndexForCurrentMedia(listOf(PlayerPlaylistItem("BV1")), "BV1", 5, 53))
    }
}
