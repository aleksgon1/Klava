package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class TypoSearchTest {
    companion object {
        private val root = if (File("src/main/assets/predict").isDirectory) File("..") else File(".")
        private val predictor by lazy { Predict { File(root, "app/src/main/assets/$it").inputStream() } }
    }

    private fun fix(word: String, before: String = "", ru: Boolean = true) =
        predictor.correct(word, before, ru, emptyMap(), "normal")

    @Test fun correctsMultipleNeighboringKeysTranspositionsAndOmissions() {
        val ru = mapOf(
            "прмвнт" to "привет", "Спсаиоб" to "Спасибо", "спсибоо" to "спасибо",
            "поажлуйтса" to "пожалуйста", "зравстувйте" to "здравствуйте",
            "сгеодян" to "сегодня", "клваиатруа" to "клавиатура",
            "Прмвнт" to "Привет", "клавитра" to "клавиатура", "телфн" to "телефон"
        )
        val en = mapOf(
            "keybozrf" to "keyboard", "keybaordd" to "keyboard", "keybrd" to "keyboard",
            "beuaitful" to "beautiful", "becasuee" to "because", "tmororw" to "tomorrow"
        )
        for ((typo, word) in ru) assertEquals(typo, word, fix(typo))
        for ((typo, word) in en) assertEquals(typo, word, fix(typo, ru = false))
    }

    @Test fun longerWordsCanRecoverThreeOrFourIndependentErrors() {
        assertEquals("здравствуйте", fix("здраствуите"))
        fun swaps(word: String, vararg positions: Int): String {
            val letters = word.toCharArray()
            for (i in positions) {
                val previous = letters[i]
                letters[i] = letters[i + 1]
                letters[i + 1] = previous
            }
            return letters.concatToString()
        }
        assertEquals("действительно", fix(swaps("действительно", 1, 4, 7, 10)))
        assertEquals("beautiful", fix(swaps("beautiful", 1, 4, 7), ru = false))
    }

    @Test fun ambiguousInputsRequireEvidenceFromContext() {
        assertNull(fix("порбиил"))
        assertEquals("пробил", fix("порбиил", "час "))
        assertNull(fix("rseaarch", ru = false))
        assertEquals("research", fix("rseaarch", "scientific ", false))
    }

    @Test fun preservesUnfamiliarNamesAndChatVocabulary() {
        for (w in listOf("Арсений", "Любомир", "Радмир", "Жорик", "Юлька", "транслит", "деплоим"))
            assertNull(w, fix(w))
        for (w in listOf("Seraphina", "Dmitrii", "dudeee"))
            assertNull(w, fix(w, ru = false))
    }

    @Test fun respectsLearnedWordsNamesKnownFormsAndSensitiveInputs() {
        for (w in listOf("привет", "скриншотами", "Петька", "Кодилия", "ИвАнОв", "спсб", "прмвнт1"))
            assertNull(w, fix(w))
        for (w in listOf("keyboard", "ghosting", "KeYboard", "C++", "first.last"))
            assertNull(w, fix(w, ru = false))
        assertNull(fix("прмвнт", "https://"))
        assertNull(fix("прмвнт", "mail@"))
        assertNull(fix("Прмвнт", "Зовут "))
        assertNull(predictor.correct("прмвнт", "", true, mapOf("Прмвнт" to 2), "normal"))
        for (profile in listOf("private", "code"))
            assertNull(predictor.correct("прмвнт", "", true, emptyMap(), profile))
    }
}
