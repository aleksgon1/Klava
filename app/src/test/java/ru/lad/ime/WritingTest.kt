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
        assertEquals("В итоге решили встретиться в 15:00.", Writing.rewrite(raw,"summary","") { _, _ ->
            calls++; "Встреча в 19:00."
        })
        assertEquals(1,calls)
    }

    @Test fun summaryKeepsDeadlinesAndCannotChangeVerbs() {
        val facts = listOf("Ирина сдаёт отчёт 14 мая.", "Павел оплачивает счёт 16 мая.",
            "Запуск 20 мая отменили.", "Решили запускать 27 мая.")
        for (intro in listOf("На встрече было 12 участников и обсуждали цвет логотипа. ".repeat(110),
            (1..55).joinToString(" ") { "В разделе $it отчёта обсуждали палитру и новый шрифт презентации." })) {
            val text = intro + " " + facts.joinToString(" ")
            val raw = Writing.highlights(text)
            assertTrue(raw.length <= 1250)
            assertTrue(facts.all { it in raw })
            for (reply in listOf("1", "2, 100", "Ирина сдала отчёт 13 мая.")) {
                val result = requireNotNull(Writing.rewrite(text, "summary", "") { _, _ -> reply })
                assertTrue(facts.all { it in result })
                assertFalse(result.contains("сдала"))
                assertTrue(result.lines().all { it.removePrefix("• ") in text })
            }
        }
    }

    @Test fun summaryKeepsSourceOrderAndNegations() {
        val text = "Готовность не подтвердили. Снимок прислали. Снимок прислали. Всё ещё проверяют."
        assertEquals("• Готовность не подтвердили.\n• Всё ещё проверяют.",
            Writing.rewrite(text,"summary","") { _, _ -> "3, 1" })
        assertNull(Writing.rewrite(text,"summary","") { _, _ -> "" })
    }
}
