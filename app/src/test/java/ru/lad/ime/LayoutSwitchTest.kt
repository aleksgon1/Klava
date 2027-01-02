package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutSwitchTest {
    private fun convert(text: String) = LayoutSwitch.fix(text) { it in setOf("привет", "мир", "hello") }

    @Test fun mapLetters() {
        assertEquals("Ghbdtn Руддщ ~; oerf", LayoutSwitch.alternate("Привет Hello Ёж щука"))
        val words = "Бюджет ёлка"
        assertEquals(words, LayoutSwitch.alternate(LayoutSwitch.alternate(words)))
    }

    @Test fun selectOnlyUnknownWordsWithKnownAlternatives() {
        assertEquals("Привет, скинь ссылку на GitHub.", convert("Ghbdtn, скинь ссылку на ПшеРги."))
        assertEquals("hello, мир!  (ПРИВЕТ)\n«привет»", convert("руддщ, мир!  (GHBDTN)\n«ghbdtn»"))
        val protected = "https://ghbdtn.ru test@ghbdtn.io /ghbdtn #ghbdtn id_ghbdtn ghbdtn25 Hello мир"
        assertEquals(protected, convert(protected))
    }
}
