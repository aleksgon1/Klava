package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test

class WritingTest {
    @Test fun editWithSpokenInstruction() {
        val result = Writing.rewrite("Встреча в среду.", "custom", "Перенеси на пятницу") { prompt, limit ->
            assertTrue(prompt.contains("Встреча в среду."))
            assertTrue(prompt.contains("Перенеси на пятницу"))
            assertTrue(limit in 1..1024)
            "Встреча в пятницу."
        }
        assertEquals("Встреча в пятницу.", result)
        assertEquals("Встреча в среду.", Writing.rewrite("Встреча во вторник.", "custom", "Замени вторник на среду") {
            _, _ -> "Встреча во среду."
        })
    }

    @Test fun incompleteOutputDoesNotOverwriteSource() {
        assertNull(Writing.rewrite("Тест", "short", "") { _, _ -> "" })
        assertNull(Writing.rewrite("Тест", "gentle", "") { _, _ -> "<think>Скрыто" })
        assertNull(Writing.rewrite("Тест<|im_end|>", "short", "") { _, _ -> error("invalid prompt") })
        assertNull(Writing.rewrite("Тест", "custom", " ") { _, _ -> error("empty instruction") })
        var i=0
        assertNull(Writing.rewrite("Вчера. ".repeat(400), "short", "") { _, _ ->
            if(i++ == 0)"Первая часть" else ""
        })
    }

    @Test fun longSummaryCoversTheEnd() {
        val raw = "Поговорим о работе. ".repeat(330)+"В итоге решили встретиться в 15:00."
        val sample = Writing.highlights(raw)
        assertTrue(sample.length<=1250)
        assertTrue(sample.contains("15:00"))
        var calls = 0
        assertEquals("Итог", Writing.rewrite(raw,"summary","") { _, _ -> calls++; "Итог" })
        assertEquals(1,calls)
    }
}
