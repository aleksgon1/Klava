package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test

class EditChangesTest {
    @Test fun returnApproximateTimeWithoutReturningFillers() {
        val source = "Ну, встретимся, наверное, около восьми у входа."
        val short = "Встретимся в восемь у входа."
        val review = EditChanges(source, short)
        assertEquals(3, review.changes.size)
        assertEquals(short, review.render(0).text)
        review.toggle(2)
        assertEquals("Встретимся около восьми у входа.", review.render(2).text)
        review.toggle(1)
        val current = review.render(2)
        assertEquals("Встретимся, наверное, около восьми у входа.", current.text)
        assertEquals("около восьми", current.text.substring(current.start, current.end).trim())
        review.toggle(0)
        assertEquals(source, review.render(0).text)
        review.toggle(2)
        assertFalse(review.restored(2))
        assertTrue(review.restored(1))
    }

    @Test fun layoutCanRestoreAdjacentWordsIndependently() {
        val review = EditChanges("Ghbdtn\tПшеРги!", "Привет\tGitHub!", true)
        assertEquals(2, review.changes.size)
        review.toggle(0)
        assertEquals("Ghbdtn\tGitHub!", review.render(1).text)
    }

    @Test fun editsRoundTripWithoutLosingBoundariesOrLineBreaks() {
        for ((before, after) in listOf(
            "  Привет, 🙂 мир!\r\nПривет." to "Привет, мир! Привет!",
            "Тут нет. Тут нет." to "Тут нет. Здесь есть.",
            "Решено!" to "Решено, пожалуй!",
            "Отчёт №1: 👍🏽" to "Отчёт №1: ✅",
            "Привет мир!" to "Я сказал привет, мир!",
            "A ".repeat(2500) to "B ".repeat(2500)
        )) {
            val review = EditChanges(before, after)
            assertEquals(after, review.render(0).text)
            review.changes.indices.forEach(review::toggle)
            assertEquals(before, review.render(0).text)
        }
    }

    @Test fun sourcePinsRetainedOccurrenceNotAnEmbeddedCopy() {
        val raw = "Отправим договор 16 мая.\r\n\r\nПлан отменили.\n" +
            "Ждём ответа. Отправим договор 16 мая. Если юрист согласует.\n" +
            "Комментарий: Отправим договор 16 мая."
        val result = requireNotNull(Writing.rewrite(raw, "summary", "") { _, _ -> "1" })
        val refs = MeetingSummary.sources(raw, " $result")
        assertEquals(result.lines().map { it.removePrefix("• ") },
            refs.map { raw.substring(it.start, it.end) })
        val quote = refs.single { raw.substring(it.start, it.end) == "Отправим договор 16 мая." }
        assertEquals(3, quote.paragraph)
        assertEquals(raw.indexOf("Отправим", raw.indexOf("Ждём")), quote.start)
        assertTrue(raw.substring(quote.end).startsWith(" Если юрист"))
        assertTrue(MeetingSummary.sources(raw, "Отправим договор 20 мая.").isEmpty())
    }

    @Test fun quotationWithLiteralBulletAndSplitLongSentence() {
        val long = "📝" + "описание ".repeat(220)
        val source = "• Решили на встрече.\n" + long
        val refs = MeetingSummary.sources(source, "• Решили на встрече.")
        assertEquals(0, refs.single().start)
        val final = Writing.blocks(long, 1200).last()
        assertEquals(source.trim().length, MeetingSummary.sources(source, final).single().end)
    }
}
