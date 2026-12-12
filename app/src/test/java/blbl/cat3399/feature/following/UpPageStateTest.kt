package blbl.cat3399.feature.following

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpPageStateTest {
    @Test fun freshAccountIgnoresOldCompletionWithTheSamePageNumber() {
        val previous = UpPageState().begin()!!
        val current = UpPageState()
        val first = current.begin()!!
        assertEquals(first.page, previous.page)
        assertFalse(current.complete(previous, true))
        assertFalse(current.fail(previous))
        assertTrue(current.loading)
        assertTrue(current.complete(first, false))
        assertEquals(2, current.nextPage)
    }

    @Test fun refreshReplacesInFlightAppendButIgnoresItsLateCallbacks() {
        val state = UpPageState()
        assertTrue(state.initial)
        state.complete(state.begin()!!, false)
        val append = state.begin()!!
        assertEquals(2, append.page)
        assertNull(state.begin())
        val refresh = state.begin(refresh = true)!!
        assertFalse(state.complete(append, true))
        assertFalse(state.fail(append))
        assertTrue(state.refreshing)
        assertNull(state.begin(refresh = true))
        assertTrue(state.complete(refresh, false))
        assertFalse(state.loading)
        assertFalse(state.end)
    }

    @Test fun failedRefreshRetainsCursorAndAllowsRetryEvenAtEnd() {
        val state = UpPageState()
        state.complete(state.begin()!!, false)
        state.complete(state.begin()!!, true)
        assertNull(state.begin())
        assertTrue(state.fail(state.begin(refresh = true)!!))
        assertTrue(state.failed)
        assertEquals(3, state.nextPage)
        assertTrue(state.end)
        val retry = state.begin()!!
        assertEquals(1, retry.page)
        assertTrue(retry.refresh)
        state.complete(retry, false)
        assertEquals(2, state.nextPage)
        assertFalse(state.failed)
    }

    @Test fun tabCursorsAreIndependentAndRetryKeepsAppendPage() {
        val archive = UpPageState()
        val sections = UpPageState()
        val first = archive.begin()!!
        sections.complete(sections.begin()!!, true)
        assertTrue(archive.refreshing)
        assertFalse(sections.initial)
        archive.complete(first, false)
        val append = archive.begin()!!
        archive.fail(append)
        val retry = archive.begin()!!
        assertEquals(2, retry.page)
        assertFalse(retry.refresh)
        assertFalse(archive.complete(append, true))
        assertTrue(archive.complete(retry, false))
        assertTrue(sections.end)
    }
}
