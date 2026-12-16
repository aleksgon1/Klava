package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationRoomTest {
    @Test fun overlayWithMissingOrUndersizedInsets() {
        assertEquals(52, NavigationRoom.padding(0, 52, 840, 840))
        assertEquals(52, NavigationRoom.padding(24, 52, 840, 840))
        assertEquals(72, NavigationRoom.padding(72, 52, 840, 840))
    }

    @Test fun consumedInsetsAndExistingBottomBarAreNotAddedTwice() {
        assertEquals(4, NavigationRoom.padding(48, 52, 840, 792))
        assertEquals(0, NavigationRoom.padding(48, 52, 840, 780))
        assertEquals(28, NavigationRoom.padding(0, 52, 840, 816))
        assertEquals(48, NavigationRoom.padding(48, 0, 840, 840))
        assertEquals(0, NavigationRoom.padding(0, 0, 840, 840))
    }
}
