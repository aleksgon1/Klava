package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeuralRepairsTest {
    private val first = "Встретимся во вторник, ой, в среду, в 3."
    private val next = "Нет, в 4 часа дня."
    private val spoken = "$first $next"
    private val corrected = "Встретимся в среду, в 16:00."

    private fun answer(buffer: SentenceBuffer, source: String, response: String = "ДА") {
        val approved = mutableListOf<Repair>()
        val result = Concise.revise(source, approved) { _, _ -> response }
        buffer.answer(source, result, approved)
    }

    @Test fun onlyAnExplicitYesCanApproveAChange() {
        for (reply in listOf("НЕТ", "", "  ", "Возможно", "ДА, перенеси на 18:00", "В четверг.")) {
            val edits = mutableListOf<Repair>()
            val value = Concise.revise(spoken, edits) { _, _ -> reply }
            assertEquals(reply, spoken, value)
            assertTrue(reply, edits.isEmpty())
            val trail = RepairTrail()
            assertEquals(spoken, trail.append(value, edits))
            assertNull(trail.finish())
        }
        val edits = mutableListOf<Repair>()
        assertEquals(spoken, Concise.revise(spoken, edits) { _, _ -> error("Model offline") })
        assertTrue(edits.isEmpty())
    }

    @Test fun disabledRepairsLeaveTheTwoSpokenValuesAlone() {
        assertEquals(listOf(first, next), Concise.spans(spoken, true, repairs = false).map { spoken.substring(it) })
        val buffer = SentenceBuffer(spaces = true, repairs = false)
        buffer.input(spoken, true)
        val emitted = StringBuilder()
        for (sentence in listOf(first, next)) {
            val step = buffer.step(true, false)
            assertEquals(sentence, step.request)
            emitted.append(step.commit)
            val value = Concise.revise(sentence) { _, _ -> "ДА" }
            assertEquals(sentence, value)
            buffer.answer(sentence, value)
        }
        val final = buffer.step(true, false)
        if (emitted.isNotEmpty()) emitted.append(' ')
        emitted.append(final.commit)
        assertTrue(final.changes.isEmpty())
        assertEquals(spoken, emitted.toString())
    }

    @Test fun spokenPauseBeforeNetReplacesTheEarlierHypothesisAndCanBeUndone() {
        assertEquals(listOf(spoken), Concise.spans(spoken, false, repairs = true).map { spoken.substring(it) })
        val buffer = SentenceBuffer(spaces = true, repairs = true)
        buffer.input(first, true)
        assertEquals(first, buffer.step(false, false).request)
        answer(buffer, first)
        assertEquals("", buffer.step(false, false).commit)
        buffer.input("Нет, в 4", false)
        val partial = buffer.step(false, false)
        assertEquals("", partial.commit)
        assertNull(partial.request)
        buffer.input(next, true)
        assertEquals(spoken, buffer.step(false, false).request)
        answer(buffer, spoken)
        val live = buffer.step(false, false)
        assertEquals(corrected, live.preview)
        assertEquals("", live.commit)
        assertTrue(live.changes.isEmpty())

        val final = buffer.step(true, false)
        assertNull(final.request)
        assertEquals(2, final.changes.size)
        val trail = RepairTrail()
        assertEquals(corrected, trail.append(final.commit, final.changes))
        val choice = checkNotNull(trail.finish())
        assertEquals(corrected, choice.value)
        choice.toggle(0)
        assertTrue(choice.usingEarlier(0))
        assertFalse(choice.usingEarlier(1))
        assertEquals("Встретимся во вторник, в 16:00.", choice.value)
        choice.toggle(1)
        assertEquals("Встретимся во вторник, в 15:00.", choice.value)
        choice.toggle(0)
        assertEquals("Встретимся в среду, в 15:00.", choice.value)
        choice.toggleOriginal()
        assertEquals(spoken, choice.value)
        choice.toggleOriginal()
        assertEquals("Встретимся в среду, в 15:00.", choice.value)
        choice.toggle(1)
        assertEquals(corrected, choice.value)
    }

    @Test fun oneVetoCannotBeOverriddenByReparsingTheFinalTranscript() {
        val other = "Приеду в четверг, нет, в пятницу."
        val trail = RepairTrail()
        val buffer = SentenceBuffer(spaces = true, repairs = true)
        buffer.input(spoken, true)
        answer(buffer, spoken, "НЕТ")
        buffer.input(other, true)
        val released = buffer.step(false, false)
        assertEquals(spoken, released.commit)
        assertTrue(released.changes.isEmpty())
        assertEquals(spoken, trail.append(released.commit, released.changes))
        assertEquals(other, released.request)
        answer(buffer, other)
        val end = buffer.step(true, false)
        assertEquals(1, end.changes.size)
        trail.append(" ", emptyList())
        assertEquals("Приеду в пятницу.", trail.append(end.commit, end.changes))
        val choice = checkNotNull(trail.finish())
        assertEquals(1, choice.changes.size)
        assertEquals("$spoken Приеду в пятницу.", choice.value)
        choice.toggle(0)
        assertEquals("$spoken Приеду в четверг.", choice.value)
    }

    @Test fun timeoutAndChangedHypothesisCannotCommitUnapprovedCorrections() {
        val buffer = SentenceBuffer(spaces = true, repairs = true)
        buffer.input(spoken, false)
        assertEquals(spoken, buffer.step(false, false).request)
        val changed = "Встреча в четверг, нет, в пятницу."
        buffer.input(changed, true)
        answer(buffer, spoken)
        val pending = buffer.step(false, false)
        assertEquals(changed, pending.preview)
        assertEquals(changed, pending.request)
        val fallback = buffer.step(true, true)
        assertEquals(changed, fallback.commit)
        assertTrue(fallback.changes.isEmpty())
        val trail = RepairTrail()
        assertEquals(changed, trail.append(fallback.commit, fallback.changes))
        assertNull(trail.finish())
    }
}
