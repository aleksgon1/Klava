package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test

class WordFileTest {
    private fun decode(text: String) = WordFile.decode(text.byteInputStream())

    @Test fun wireFormatMatchesWindows() {
        val words = listOf("Клавдия", "GigaAM", "Wi-Fi", "O’Brien", "Ёлка")
        val text = "Klavdia-words-v1\t5\nКлавдия\nGigaAM\nWi-Fi\nO’Brien\nЁлка\n"
        assertArrayEquals(text.encodeToByteArray(), WordFile.encode(words))
        assertEquals(words, decode(text))
        assertEquals(words, decode("\uFEFF" + text.replace("\n", "\r\n")))
        val rows = WordFile.preview(words, emptyList())
        assertEquals(listOf(true, false, false, false, true), rows.map { it.next.ru })
        assertTrue(rows.all { it.previous.isEmpty() && it.next.scope == "manual" && it.next.weight == 20 })
        val input = PersonalInput(rows.map { it.next })
        assertEquals("Wi-Fi O’Brien Wi-Fi. my-wi-fi wi-fi.org", input.replace(
            "wi-fi o’brien wi-fi. my-wi-fi wi-fi.org", "normal", false))
    }

    @Test fun noLearnedHistoryOrCorrectionSourcesAreExported() {
        val entries = listOf(Entry("Клавдия", true, "manual", 20),
            Entry("GitHub", false, "manual", 20),
            Entry("история", true, "normal", 9),
            Entry("Город", true, "swap:work:горот", 4),
            Entry("личная фраза", true, "phrase:chat", 21),
            Entry("слово", true, "chat", 17))
        val words = WordFile.exportable(entries)
        assertEquals(listOf("GitHub", "Клавдия"), words)
        assertEquals("Klavdia-words-v1\t2\nGitHub\nКлавдия\n", WordFile.encode(words).decodeToString())
    }

    @Test fun previewSkipsAlreadyPresentWordsAndSeparatesConflicts() {
        val manual = Entry("Devops", false, "manual", 20)
        val entries = listOf(manual, Entry("DevOps", false, "chat", 3),
            Entry("GitHub", false, "manual", 20), Entry("город", true, "work", 1))
        val preview = WordFile.preview(listOf("DevOps", "GitHub", "Город"), entries)
        assertEquals(listOf("DevOps", "Город"), preview.map { it.next.word })
        assertEquals(listOf(manual), preview.first().previous)
        assertTrue(preview.last().previous.isEmpty())
        val result = entries - manual + preview.map { it.next }
        assertTrue(WordFile.preview(listOf("DevOps", "Город"), result).isEmpty())
        assertEquals("DevOps", PersonalInput(result).replace("devops", "normal", false))
    }

    @Test fun rejectsMalformedWordsHeadersAndOversizedPayloads() {
        for (word in listOf("", "две записи", "x@d.ru", "GitНub", "Word123", "../Word", "one\ttwo",
                "two\nmore", "One-", "a".repeat(49), "one\u202etwo")) {
            assertThrows(IllegalArgumentException::class.java) { decode("Klavdia-words-v1\t1\n$word\n") }
        }
        for (file in listOf("one\n", "Klavdia-words-v1\t2\none\n", "Klavdia-words-v1\t2\nWord\nword\n",
                "a".repeat(256 * 1024 + 1))) {
            assertThrows(IllegalArgumentException::class.java) { decode(file) }
        }
        val malformed = "Klavdia-words-v1\t1\n".encodeToByteArray() + byteArrayOf(-1)
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            WordFile.decode(malformed.inputStream())
        }
    }
}
