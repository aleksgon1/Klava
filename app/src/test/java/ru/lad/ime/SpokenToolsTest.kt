package ru.lad.ime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenToolsTest {
    @Test fun sharedDesktopAndAndroidFixtures() {
        val root = if (File("src/main/assets/predict").isDirectory) File("..") else File(".")
        val cases = File(root, "tools/spoken_test.tsv").readLines().filter { it.isNotBlank() }
        assertTrue(cases.size >= 40)
        for (line in cases) {
            val (flags, spoken, expected) = line.split('\t')
            val value = SpokenTools.format(spoken.replace("\\n", "\n"), 'c' in flags, 't' in flags,
                'l' in flags, 'p' in flags)
            assertEquals(spoken, expected.replace("\\n", "\n").replace("<empty>", ""), value)
        }
    }

    @Test fun editsNeedOneApprovalAndCanBeUndone() {
        for ((raw, expected) in listOf(
            "Отправь Саше, ой, Маше фотографии." to "Отправь Маше фотографии.",
            "Купи красную, нет, синюю футболку." to "Купи синюю футболку.",
            "Купи красную. Нет, синюю футболку." to "Купи синюю футболку.",
            "Я хотел сказать, что… хотя давай по-другому, когда ты приедешь?" to "Когда ты приедешь?",
            "Я хотел сказать, что. Хотя давай по-другому. Когда ты приедешь?" to "Когда ты приедешь?"
        )) {
            assertEquals(listOf(raw.indices), Concise.spans(raw, true, true))
            val accepted = mutableListOf<Repair>()
            val base = Concise.revise(raw, accepted) { prompt, _ ->
                assertTrue(prompt.contains(expected))
                "ДА"
            }
            assertEquals(1, accepted.size)
            assertEquals(expected, Repairs.render(base, accepted, emptySet()))
            assertEquals(raw, base)
            accepted.clear()
            assertEquals(raw, Concise.revise(raw, accepted) { _, _ -> "НЕТ" })
            assertTrue(accepted.isEmpty())
        }
    }
}
