package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test

class VoicePauseTest {
    private val field = VoiceField("test", 99, 414, 22, null, 1)
    private val at = Span(10, 5, 5, "Фраза", "", " справа")
    private fun saved(f: VoiceField = field, pos: Span = at, limited: Boolean = false) =
        VoicePause(f, pos, 700, "Фраза", false, "normal", true, limited)

    @Test fun acceptsExactFieldAndExpires() {
        val p = saved()
        val reconnected = at.copy(session = 11)
        assertTrue(p.accepts(field, at, 701))
        assertTrue(p.accepts(field, reconnected, 300699))
        assertFalse(p.accepts(field, at, 300700))
        assertFalse(p.accepts(field.copy(id = 33), reconnected, 800))
        assertFalse(p.accepts(field.copy(pid = 415), at, 800))
        assertFalse(p.accepts(field.copy(pkg = "other"), at, 800))
        assertFalse(p.accepts(null, at, 800))
        assertFalse(p.accepts(field, null, 800))
        assertFalse(p.accepts(field, at.copy(start=4, end=4), 800))
        assertFalse(p.accepts(field, at.copy(left="Друго"), 800))
        assertFalse(p.accepts(field, at.copy(right=""), 800))
    }

    @Test fun noReconnectWithoutDistinctContextOrWithNoLearning() {
        val blank = Span(9, 0, 0, "", "", "")
        assertTrue(saved(pos=blank).accepts(field, blank, 701))
        assertFalse(saved(pos=blank).accepts(field, blank.copy(session=11), 701))
        val anon = field.copy(id=-1)
        assertFalse(saved(anon).accepts(anon, at.copy(session=11), 701))
        assertFalse(saved(limited=true).accepts(field, at.copy(session=11), 701))
    }
}
