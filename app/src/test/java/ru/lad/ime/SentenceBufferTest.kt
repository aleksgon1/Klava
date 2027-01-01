package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test

class SentenceBufferTest {
    private val b = SentenceBuffer(true)
    private fun step(end: Boolean = false) = b.step(end, false)

    @Test fun onlyCompletedSentencesCanChangeBeforeStop() {
        b.input("Собственно говоря, я не могу", false)
        assertNull(step().request)
        val first = "Собственно говоря, я не могу в 15:30."
        b.input("$first Потом", false)
        assertEquals(first, step().request)
        b.answer(first, "Я не могу в 15:30.")
        val seen = step()
        assertEquals("", seen.commit)
        assertEquals("Я не могу в 15:30. Потом", seen.preview)
        b.input("$first Потом зайду", true)
        val confirmed = step()
        assertEquals("Я не могу в 15:30.", confirmed.commit)
        assertEquals("Потом зайду", confirmed.preview)
        assertNull(confirmed.request)
        assertEquals("Потом зайду", step(true).request)
        b.answer("Потом зайду", "Потом зайду")
        assertEquals("Потом зайду", step(true).commit)
        assertEquals("", step(true).commit)
    }

    @Test fun staleAnswerNeverOverridesNewRecognition() {
        b.input("Я приду.", false)
        val old = step().request!!
        b.input("Я не приду.", true)
        b.answer(old, "Я приду.")
        val next = step()
        assertEquals("Я не приду.", next.request)
        assertEquals("Я не приду.", next.preview)
        assertEquals("", next.commit)
    }

    @Test fun acousticPauseKeepsTheSameSentenceAndSplitsOffNext() {
        b.input("Мы в конечном", true)
        assertNull(step().request)
        b.input("итоге выбрали 5. Дальше", true)
        assertEquals("Мы в конечном итоге выбрали 5.", step().request)
        b.answer(step().request!!, "Мы в итоге выбрали 5.")
        assertEquals("Мы в итоге выбрали 5.", step().commit)
        b.input("не пойдём.", true)
        assertEquals("Дальше не пойдём.", step().request)
    }

    @Test fun deadlinePreservesAcceptedCorrectionsAndAllRemainingWords() {
        b.input("Я как бы хотел узнать. И ещё не закончил", true)
        b.answer(step().request!!, "Я хотел узнать.")
        assertEquals("Я хотел узнать. И ещё не закончил", b.step(true, true).commit)
    }

    @Test fun failedLoadConfirmsOnlyStableAudio() {
        b.input("Ну, я хотел спросить", true)
        b.input("как", false)
        val step = b.step(false, true)
        assertEquals("Я хотел спросить", step.commit)
        assertEquals("как", step.preview)
        assertNull(step.request)
    }
}
