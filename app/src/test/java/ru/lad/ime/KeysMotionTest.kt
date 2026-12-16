package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test
import ru.lad.ime.KeysMotion.Phase

class KeysMotionTest {
    private fun motion(value: String, c: KeysConfig = KeysConfig(), right: Boolean = false, last: Boolean = true,
                       slop: Float = 8f): KeysMotion {
        val keys = KeysLayout.zones(c, KeysLayout.rows(c, 0), 360f, 250f, 1f)
        val z = if (last) keys.last { it.key.value == value } else keys.first { it.key.value == value }
        return KeysMotion(c, z, if (right) z.right - 2f else z.x, z.y, 1f, slop)
    }
    private fun KeysMotion.drag(x: Float = 0f, y: Float = 0f) = move(downX + x, downY + y)

    @Test fun independentTapsAndSwipes() {
        val a = motion("й")
        val b = motion("ц")
        a.drag(3f, 4f)
        b.drag(-2f, 1f)
        assertEquals(Phase.TAP, a.phase)
        assertEquals(Phase.TAP, b.phase)
        a.drag(40f)
        a.hold()
        a.drag(-30f)
        assertEquals(Phase.SWIPE, a.phase)
        assertEquals(Phase.TAP, b.phase)
        val largeSlop = motion("е", slop = 44f)
        largeSlop.drag(35f)
        assertEquals(Phase.TAP, largeSlop.phase)
        largeSlop.hold()
        assertEquals(Phase.POPUP, largeSlop.phase)
    }

    @Test fun languageShiftWinsAgainstMicAndReturnMovement() {
        val c = KeysConfig(mode = "split")
        for (right in listOf(true, false)) {
            val a = motion(":space", c, right = true, last = right)
            a.drag(-29f)
            assertEquals(Phase.TAP, a.phase)
            a.drag(-33f)
            a.hold()
            a.drag(40f)
            assertEquals(":lang", a.finish())
        }
        val mic = motion(":space", c, right = true)
        mic.hold()
        mic.drag(-40f)
        assertEquals(":mic", mic.finish())
        val left = motion(":space", c, right = true, last = false)
        left.hold()
        assertEquals(Phase.WAIT_UP, left.phase)
    }

    @Test fun cursorRequiresHoldAndUpBeforeHorizontalOrVerticalMovement() {
        val cursor = motion(":space")
        cursor.hold()
        assertNull(cursor.drag(0f, -17f))
        assertEquals(Phase.CURSOR, cursor.phase)
        assertEquals(":cursor:2", cursor.drag(26f, -17f))
        assertEquals(":line:-1", cursor.drag(26f, -41f))
        assertEquals(":cursor:-1", cursor.drag(13f, -41f))
        assertNull(cursor.finish())
    }

    @Test fun backspaceSupportsReversibleSelectionAndCancellation() {
        val words = motion(":del")
        assertEquals(":selectWords:2", words.drag(-47f))
        assertNull(words.drag(-48f))
        assertEquals(":selectWords:1", words.drag(-34f))
        assertEquals(":selectWords:0", words.drag(0f))
        assertEquals(":cancelWords", words.finish())
        assertEquals(":selectWords:4", words.drag(-99f))
        assertEquals(":deleteWords", words.finish())
        assertEquals(":cancelWords", words.cancel())
        assertNull(words.finish())
        val repeat = motion(":del")
        repeat.hold()
        repeat.drag(-58f)
        assertEquals(Phase.REPEAT, repeat.phase)
    }

    @Test fun globeAndHiddenGlobeMenuAndCancel() {
        val menu = motion(":lang")
        menu.hold()
        assertEquals(":menu", menu.finish())
        menu.cancel()
        assertNull(menu.finish())
        val comma = motion(",", KeysConfig(globe = "hidden"))
        comma.hold()
        assertEquals(":menu", comma.finish())
    }

    @Test fun secureOnlyAllowsStaticTaps() {
        for (value in listOf(":space", ":lang", ":del", "е")) {
            val protected = motion(value, KeysConfig(secure = true), right = true)
            protected.hold()
            assertEquals(Phase.TAP, protected.phase)
            assertNull(protected.drag(-145f, -35f))
            assertNull(protected.finish())
            assertEquals(Phase.CANCELLED, protected.phase)
        }
    }
}
