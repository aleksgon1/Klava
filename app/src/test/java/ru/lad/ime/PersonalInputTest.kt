package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test

class PersonalInputTest {
    @Test fun appliesOnlyConfirmedCorrectionsInProfileAndLeavesAddressesAlone() {
        val input = PersonalInput(listOf(
            Entry("Ковалёв", true, "swap:work:ковалев", 2),
            Entry("Антон", true, "swap:work:антонн", 1),
            Entry("Клавдия", true, "manual", 20)
        ))
        val source = "Позвони, ковалев! Антонн ждёт."
        assertEquals("Позвони, Ковалёв! Антонн ждёт.", input.replace(source, "work", true))
        assertEquals(source, input.replace(source, "work", false))
        assertEquals(source, input.replace(source, "normal", true))
        assertEquals("Клавдия", input.replace("клавдия", "normal", false))
        for (mode in listOf("private", "code"))
            assertEquals("клавдия ковалев", input.replace("клавдия ковалев", mode, true))
        val protected = "ковалев.рф ковалев@example.org @ковалев #ковалев 123ковалев ковалев-бизнес"
        assertEquals(protected, input.replace(protected, "work", true))
        assertTrue(PersonalInput.replacement("Ковалев", "Ковалёв"))
        assertTrue(PersonalInput.replacement("Klavdia", "Klavdiya"))
        for (invalid in listOf("Сегодня", "Ковалев", "Ковале7", "Kovalev", "чужое слово"))
            assertFalse(PersonalInput.replacement("Ковалев", invalid))
    }

    @Test fun observesOnlyTheEditedTokenAtTheSamePosition() {
        val typed = Span(9, 11, 11, "Зовут Артмя", "", " сейчас")
        val selected = Span(9, 6, 11, "Зовут ", "Артмя", " сейчас")
        val watch = EditWatch.start(typed, true)!!
        assertEquals(watch, EditWatch.start(selected, false))
        assertEquals("Артём", watch.replacement(11, "Зовут Артём", " сейчас"))
        assertNull(watch.replacement(11, "Зовут Артём", " позже"))
        assertNull(watch.replacement(11, "Ждали Артём", " сейчас"))
        assertNull(watch.replacement(10, "Зовут Артём", " сейчас"))
        assertNull(EditWatch.start(typed, false))
        assertNull(EditWatch.start(selected.copy(right="@email.org"), false))
        assertNull(EditWatch.start(selected.copy(left="git "), false))
    }

    @Test fun chainsOnlyExplicitlyConfirmedWords() {
        val chain = WordChain()
        assertNull(chain.confirm("Внешнее ", "Добрый"))
        assertEquals("добрый день", chain.confirm("Внешнее Добрый ", "день"))
        assertEquals("добрый день коллеги", chain.confirm("Добрый день ", "коллеги"))
        assertNull(chain.confirm("Добрый день, коллеги! ", "Когда"))
        chain.clear()
        assertNull(chain.confirm("Когда ", "встреча"))
        assertNull(chain.confirm("встреча ", "word"))
        assertNull(chain.confirm("word ", "secret123"))
    }

    @Test fun previousTwoWordsAffectNextWordWithoutMixingProfiles() {
        val input = PersonalInput(listOf(
            Entry("всем доброе утро", true, "phrase:work", 3),
            Entry("доброе дело", true, "phrase:work", 5),
            Entry("всем хорошего дня", true, "phrase:work", 1)
        ))
        val both = input.context("work", true, "Желаю всем доброе ")
        assertEquals("утро", both.maxByOrNull { it.value }?.key)
        assertEquals(mapOf("доброе утро" to 3), input.context("work", true, "Всем "))
        for (p in listOf("private", "chat", "normal"))
            assertTrue(input.context(p, true, "Всем ").isEmpty())
        assertTrue(input.context("work", false, "Всем ").isEmpty())
    }

    @Test fun adaptsOnlyAfterRepeatedCorrectionsAtSharedEdge() {
        fun zone(value: String, x: Float) = Zone(Face(value), x, 0f, x+100f, 80f)
        val zones = listOf(zone("a", 0f), zone("s", 100f), zone(":del", 200f))
        val bias = TapBias()
        var record = ""
        var time = 0L
        fun tap(i: Int, x: Float, layout: String = "normal") =
            bias.tap(zones, i, x, layout, (++time)*100, zones[i].key.value) { record = it }
        repeat(3) {
            assertEquals("a", tap(0, 94f))
            tap(2, 225f)
            tap(1, 140f)
        }
        assertTrue(record.isNotEmpty())
        bias.reset()
        assertEquals("s", tap(0, 94f))
        assertEquals("a", tap(0, 51f))
        assertEquals("a", tap(0, 94f, "split"))
        bias.load("")
        assertEquals("a", tap(0, 94f))
    }
}
