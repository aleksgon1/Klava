package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class DictationTest {
    @Test fun speechCleanupExamples() {
        val root = if (File("src/main/assets/predict").isDirectory) File("..") else File(".")
        val examples = File(root, "tools/fillers_test.tsv").readLines()
        check(examples.size >= 50)
        for (line in examples) {
            val (spoken, expected) = line.split('\t')
            assertEquals(spoken, expected, Fillers.clean(spoken))
        }
        assertEquals("Мы дома.\nЯ зайду.\n\nНет.", Fillers.clean("Мы дома.\nНу, я зайду.\n\nНет."))
    }

    @Test fun cleanupOnlyAppliesToFinalAutomaticDictation() {
        val spoken = "Ну, я хочу спросить."
        val on = Dictation.Fragments("auto", true)
        assertEquals(spoken, on.next(spoken, false, false, true, true))
        assertEquals("Я хочу спросить.", on.next(spoken, true, false, true, true))
        for (mode in listOf("auto", "manual", "literal")) {
            val raw = "Ну, я хочу спросить вопросительный знак"
            val expected = Dictation.format(raw, mode, true, true)
            assertEquals(expected, Dictation.Fragments(mode, false).next(raw, true, false, true, true))
            if (mode != "auto") assertEquals(expected,
                Dictation.Fragments(mode, true).next(raw, true, false, true, true))
        }
    }

    @Test fun speechOverlapUsesTheUneditedSourceAndIgnoresPreviews() {
        val fragments = Dictation.Fragments("auto", true)
        assertEquals("Мы приедем завтра", fragments.next("Мы приедем эээ завтра", true, false, true, false))
        assertEquals("к обеду", fragments.next("приедем эээ завтра к обеду", false, true, true, false))
        assertEquals("к вечеру", fragments.next("приедем эээ завтра к вечеру", true, true, true, false))
    }

    private fun manual(text: String, multi: Boolean = true, cap: Boolean = true) =
        Dictation.format(text, "manual", multi, cap)

    @Test fun everyRussianCommandInContext() {
        val examples = mapOf(
            "точка" to "Раз. Два", "запятая" to "Раз, два",
            "вопросительный знак" to "Раз? Два", "восклицательный знак" to "Раз! Два",
            "двоеточие" to "Раз: два", "точка с запятой" to "Раз; два",
            "многоточие" to "Раз… Два", "тире" to "Раз — два", "дефис" to "Раз-два",
            "новая строка" to "Раз\nДва", "плюс" to "Раз + два", "минус" to "Раз − два",
            "собака" to "Раз @два", "решётка" to "Раз #два", "решетка" to "Раз #два",
            "открыть скобку" to "Раз (два", "закрыть скобку" to "Раз) два",
            "процент" to "Раз% два", "слеш" to "Раз/два", "слэш" to "Раз/два",
            "нижнее подчёркивание" to "Раз_два", "нижнее подчеркивание" to "Раз_два"
        )
        for ((cmd, expected) in examples) assertEquals(cmd, expected, manual("раз $cmd два"))
    }

    @Test fun everyEnglishCommandInContext() {
        val examples = mapOf(
            "period" to "One. Two", "comma" to "One, two", "question mark" to "One? Two",
            "exclamation mark" to "One! Two", "colon" to "One: two", "semicolon" to "One; two",
            "ellipsis" to "One… Two", "dash" to "One — two", "hyphen" to "One-two",
            "new line" to "One\nTwo", "plus" to "One + two", "minus" to "One − two",
            "at sign" to "One @two", "hash sign" to "One #two",
            "open parenthesis" to "One (two", "close parenthesis" to "One) two",
            "percent sign" to "One% two", "slash" to "One/two", "underscore" to "One_two"
        )
        for ((cmd, expected) in examples) assertEquals(cmd, expected, manual("one $cmd two"))
    }

    @Test fun commandsRequireWholeWordsAndUseLongestMatch() {
        assertEquals("А; б. В", manual("а ТОЧКА С ЗАПЯТОЙ б точка в"))
        assertEquals("План:\nКупить хлеб", manual("план двоеточие новая строка купить хлеб"))
        assertEquals("Абзац (yes), ещё", manual("абзац открыть скобку yes close parenthesis comma ещё"))
        assertEquals("Точкаком dogsat sign", manual("точкаком dogsat sign"))
        assertEquals("Меню, English", manual("меню comma English"))
        assertEquals("@user #метка", manual("собака user решётка метка"))
        assertEquals("Не отправляй сообщение", manual("не отправляй сообщение"))
    }

    @Test fun singleLineNeverEmitsReturnOrEditorAction() {
        assertEquals("План: Купить хлеб", manual("план двоеточие новая строка купить хлеб", false))
        assertEquals(" ", manual("new line", false))
        assertEquals("\n", manual("новая строка"))
        assertEquals("buy bread. pay", manual("buy bread period pay", cap = false))
        assertEquals("One Two Three", Dictation.format("one\r\ntwo\u2028three", "auto", false, true))
        assertEquals("New line", Dictation.format("new\nline", "literal", false, true))
    }

    @Test fun autoAndLiteralDoNotExecuteSpokenCommands() {
        val words = "точка, собака запятая. новая строка!"
        assertEquals("Точка, собака запятая. Новая строка!", Dictation.format(words, "auto", true, true))
        assertEquals("Точка собака запятая новая строка", Dictation.format(words, "literal", true, true))
        assertEquals("план двоеточие новая строка купить хлеб",
            Dictation.format("план двоеточие новая строка купить хлеб", "literal", true, false))
        assertEquals("Question mark semicolon plus", Dictation.format("question mark semicolon plus", "literal", true, true))
        assertEquals("Hello world", manual("hello, world!"))
        assertEquals("", manual("   "))
        assertEquals("", manual("…"))
    }

    @Test fun protectedValuesRemainIntact() {
        assertEquals("I’m sure I don't", manual("I’m sure I don't!"))
        assertEquals("В 15:30 сумма 1,23", manual("в 15:30 сумма 1,23."))
        assertEquals("iPhone OpenWrt 192.0.2.1", manual("iPhone OpenWrt 192.0.2.1"))
        assertEquals("https://example.org/a-b user@example.org", manual("https://example.org/a-b user@example.org"))
    }

    @Test fun overlapIsOnlyTrimmedAtSegmentBoundary() {
        assertEquals("и молоко", Dictation.mergeOverlap("мы купили хлеб", "Купили хлеб, и молоко"))
        assertEquals("go go", Dictation.mergeOverlap("ready to go", "to go go go"))
        assertEquals("да да", Dictation.mergeOverlap("да да", "да да"))
        assertEquals("ещё раз", Dictation.mergeOverlap("скажи ещё", "ещё раз"))
        assertEquals("и купили хлеб", Dictation.mergeOverlap("мы купили хлеб", "и купили хлеб"))
        assertEquals("", Dictation.mergeOverlap("план на вечер", "на вечер"))
        assertEquals("Hello", Dictation.mergeOverlap("", " Hello "))
        assertEquals("", Dictation.mergeOverlap("Hello", ""))
    }
}
