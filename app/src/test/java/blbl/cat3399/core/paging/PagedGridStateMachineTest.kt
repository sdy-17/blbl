package blbl.cat3399.core.paging

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PagedGridStateMachineTest {
    @Test
    fun failedRefreshCanResumeAtTheCommittedPage() = runTest {
        val machine = PagedGridStateMachine(initialKey = 1)
        machine.resetTo(nextKey = 6)
        val committed = machine.snapshot()
        machine.reset()
        val failure = runCatching {
            machine.loadNextPage(
                isRefresh = true,
                fetch = { error("offline") },
                reduce = { key, _ -> PagedGridStateMachine.Update(listOf(key), key + 1, false) },
            )
        }
        assertTrue(failure.isFailure)
        machine.resetTo(committed.nextKey, committed.endReached)
        val retry = machine.loadNextPage(
            isRefresh = false,
            fetch = { it },
            reduce = { key, _ -> PagedGridStateMachine.Update(listOf(key), key + 1, false) },
        )
        assertEquals(listOf(6), retry.appliedOrNull()?.items)
        assertEquals(7, machine.snapshot().nextKey)
    }

    @Test
    fun cancelledRefreshRestoresTheLastPageAndBlocksAppends() = runTest {
        val machine = PagedGridStateMachine(initialKey = 1)
        machine.resetTo(nextKey = 8, endReached = true)
        val committed = machine.snapshot()
        machine.reset()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val request = launch {
            machine.loadNextPage(
                isRefresh = true,
                fetch = {
                    started.complete(Unit)
                    gate.await()
                },
                reduce = { key, _ -> PagedGridStateMachine.Update(listOf(key), key + 1, false) },
            )
        }
        started.await()
        machine.resetTo(committed.nextKey, committed.endReached)
        request.cancelAndJoin()
        assertEquals(8, machine.snapshot().nextKey)
        assertTrue(machine.snapshot().endReached)
        assertFalse(machine.snapshot().isLoading)
        val result = machine.loadNextPage(
            isRefresh = false,
            fetch = { error("exhausted feed must stay closed") },
            reduce = { key, _ -> PagedGridStateMachine.Update(listOf(key), key + 1, false) },
        )
        assertTrue(result is PagedGridStateMachine.LoadResult.Skipped)
        machine.reset()
        assertFalse(machine.snapshot().endReached)
    }

    @Test
    fun reset_should_ignore_in_flight_request() =
        runTest {
            val machine = PagedGridStateMachine(initialKey = 1)
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()

            val job =
                launch {
                    val result =
                        machine.loadNextPage(
                            isRefresh = true,
                            fetch = { key ->
                                started.complete(Unit)
                                gate.await()
                                key
                            },
                            reduce = { key, _ ->
                                PagedGridStateMachine.Update(
                                    items = listOf("item"),
                                    nextKey = key + 1,
                                    endReached = false,
                                )
                            },
                        )

                    assertTrue(result is PagedGridStateMachine.LoadResult.IgnoredStale)
                }

            started.await()
            machine.reset()
            gate.complete(Unit)
            job.join()

            val s = machine.snapshot()
            assertEquals(1, s.nextKey)
            assertFalse(s.isLoading)
            assertFalse(s.endReached)
        }

    @Test
    fun end_reached_should_skip_load() =
        runTest {
            val machine = PagedGridStateMachine(initialKey = 1)
            var fetchCount = 0

            val first =
                machine.loadNextPage(
                    isRefresh = true,
                    fetch = { key ->
                        fetchCount++
                        key
                    },
                    reduce = { key, _ ->
                        PagedGridStateMachine.Update(
                            items = emptyList<String>(),
                            nextKey = key,
                            endReached = true,
                        )
                    },
                )
            assertTrue(first is PagedGridStateMachine.LoadResult.Applied)

            val second =
                machine.loadNextPage(
                    isRefresh = false,
                    fetch = {
                        fetchCount++
                        it
                    },
                    reduce = { key, _ ->
                        PagedGridStateMachine.Update(
                            items = listOf("never"),
                            nextKey = key + 1,
                            endReached = false,
                        )
                    },
                )
            assertTrue(second is PagedGridStateMachine.LoadResult.Skipped)
            assertEquals(1, fetchCount)
        }

    @Test
    fun exception_should_not_lock_state_machine() =
        runTest {
            val machine = PagedGridStateMachine(initialKey = 1)
            var attempts = 0

            runCatching {
                machine.loadNextPage(
                    isRefresh = false,
                    fetch = {
                        attempts++
                        error("boom")
                    },
                    reduce = { key, _ ->
                        PagedGridStateMachine.Update(
                            items = emptyList<Unit>(),
                            nextKey = key,
                            endReached = false,
                        )
                    },
                )
            }
            assertEquals(1, attempts)

            val s1 = machine.snapshot()
            assertEquals(1, s1.nextKey)
            assertFalse(s1.isLoading)
            assertFalse(s1.endReached)

            val ok =
                machine.loadNextPage(
                    isRefresh = false,
                    fetch = { key ->
                        attempts++
                        key
                    },
                    reduce = { key, _ ->
                        PagedGridStateMachine.Update(
                            items = listOf("ok"),
                            nextKey = key + 1,
                            endReached = false,
                        )
                    },
                )
            assertTrue(ok is PagedGridStateMachine.LoadResult.Applied)

            val s2 = machine.snapshot()
            assertEquals(2, s2.nextKey)
            assertFalse(s2.isLoading)
        }
}

