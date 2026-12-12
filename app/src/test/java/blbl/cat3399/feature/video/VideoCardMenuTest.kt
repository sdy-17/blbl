package blbl.cat3399.feature.video

import org.junit.Assert.*
import org.junit.Test

class VideoCardMenuTest {
    private val menu = VideoCardMenu(4)

    @Test fun switchingFromTouchToRemoteRequiresSelectionBeforeActivation() {
        menu.open("a", pointer = true)
        assertNull(menu.selection)
        assertNull(menu.confirm())
        assertEquals(0, menu.selection)
        assertEquals(0, menu.confirm())
    }

    @Test fun bothArrowsCanEnterAnUnselectedTouchMenu() {
        menu.open("a", pointer = true)
        assertTrue(menu.move(right = false))
        assertEquals(3, menu.selection)
        menu.open("a", pointer = true)
        assertNull(menu.selection)
        assertTrue(menu.move(right = true))
        assertEquals(0, menu.selection)
    }

    @Test fun heldArrowsUseCurrentSelectionAndStopAtTheGridBoundary() {
        menu.open("a", pointer = false)
        assertEquals(0, menu.selection)
        assertFalse(menu.move(right = false))
        repeat(3) { assertTrue(menu.move(right = true)) }
        assertEquals(3, menu.selection)
        assertFalse(menu.move(right = true))
        assertTrue(menu.move(right = false))
        assertEquals(2, menu.confirm())
    }

    @Test fun switchingCardsAndClosingDiscardThePreviousSelection() {
        menu.open("a", pointer = false)
        menu.move(right = true)
        menu.open("a", pointer = false)
        assertEquals(1, menu.selection)
        menu.open("b", pointer = false)
        assertEquals("b", menu.key)
        assertEquals(0, menu.selection)
        menu.close()
        assertNull(menu.key)
        assertNull(menu.confirm())
        assertFalse(menu.move(right = true))
        assertNull(menu.selection)
    }
}
