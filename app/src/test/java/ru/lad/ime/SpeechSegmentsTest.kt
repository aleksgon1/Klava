package ru.lad.ime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSegmentsTest {
    private val previews = mutableListOf<FloatArray>()
    private val finals = mutableListOf<Pair<FloatArray, Boolean>>()
    private val vad = SpeechSegments({ previews.add(it) }, { signal, seam -> finals.add(signal to seam) })
    private fun voice(frames: Int) = ShortArray(frames * SpeechSegments.FRAME) { i ->
        ((i % 101 - 50) * 135).toShort()
    }
    private fun quiet(frames: Int) = ShortArray(frames * SpeechSegments.FRAME)

    @Test fun silenceAndClicksAreNotSpeech() {
        vad.accept(quiet(1600))
        vad.accept(voice(2))
        vad.accept(quiet(100))
        vad.finish()
        assertTrue(previews.isEmpty())
        assertTrue(finals.isEmpty())
    }

    @Test fun waitsSixHundredMillisecondsAndFinishesOnce() {
        vad.accept(voice(50))
        vad.accept(quiet(29))
        assertTrue(finals.isEmpty())
        vad.accept(quiet(1))
        assertEquals(1, finals.size)
        assertFalse(finals.first().second)
        vad.accept(quiet(400))
        vad.accept(voice(20))
        vad.finish()
        vad.finish()
        assertEquals(2, finals.size)
        assertFalse(finals.last().second)
    }

    @Test fun partialCadenceAndArbitraryReadLengths() {
        val signal = voice(151)
        var start = 0
        while (start < signal.size) {
            val end = minOf(start + 137, signal.size)
            vad.accept(signal.copyOfRange(start, end))
            start = end
        }
        vad.finish()
        assertEquals(List(18) { 2560 }, previews.map { it.size })
        val expected = FloatArray(signal.size) { signal[it] / 32768f }
        assertArrayEquals(expected.copyOf(18*2560), previews.reduce { left, right -> left + right }, 0f)
        assertArrayEquals(expected, finals.single().first, 0f)
    }

    @Test fun attackAndTailStayInSyncWithTheFinalClip() {
        vad.accept(quiet(812)) // wrap the ring first
        vad.accept(voice(27))
        vad.finish()
        val first = finals.single().first
        assertEquals((7 + 27) * SpeechSegments.FRAME, first.size)
        assertEquals(listOf(4800, 2560, 2560), previews.map { it.size })
        val heard = previews.reduce { a,b -> a+b }
        assertArrayEquals(first.copyOf(heard.size), heard, 0f)
        assertEquals(3 * SpeechSegments.FRAME, first.size - heard.size)
    }

    @Test fun onlyContinuousSpeechOverlaps() {
        val signal = voice(850)
        vad.accept(signal)
        assertEquals(93 + 12, previews.size)
        assertEquals(1, finals.size)
        assertFalse(finals.first().second)
        vad.finish()
        assertEquals(2, finals.size)
        val first = finals.first().first
        val (last, seam) = finals.last()
        assertArrayEquals(last.copyOf(4800 + 2560), previews[93], 0f)
        assertEquals(240000, first.size)
        assertEquals(32000 + 4800, last.size)
        assertTrue(seam)
        assertArrayEquals(first.copyOfRange(first.size - 4800, first.size), last.copyOf(4800), 0f)
        val combined = first + last.copyOfRange(4800, last.size)
        assertArrayEquals(FloatArray(signal.size) { signal[it] / 32768f }, combined, 0f)
    }

    @Test fun noEmptyTailAtExactLimit() {
        vad.accept(voice(750))
        vad.accept(quiet(40))
        vad.finish()
        assertEquals(1, finals.size)
    }

    @Test fun resetDropsUnfinishedAudio() {
        vad.accept(voice(43))
        vad.accept(ShortArray(155) { 10000 })
        vad.clear()
        vad.finish()
        assertTrue(finals.isEmpty())
    }
}
