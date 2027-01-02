package ru.lad.ime

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Portable, explicitly selected single spellings. See desktop/lad/word_file.py. */
internal object WordFile {
    private const val MAGIC = "Klavdia-words-v1"
    private const val MAX_BYTES = 256 * 1024
    const val MAX_WORDS = 2048
    private val ru = Regex("[А-Яа-яЁё]+(?:[-’'][А-Яа-яЁё]+)*")
    private val en = Regex("[A-Za-z]+(?:[-’'][A-Za-z]+)*")

    fun valid(word: String, russian: Boolean) =
        word.length in 1..48 && (if (russian) ru else en).matches(word)

    private fun checkWords(words: List<String>) {
        require(words.size in 1..MAX_WORDS)
        require(words.all { valid(it, true) || valid(it, false) })
        require(words.distinctBy { it.lowercase() }.size == words.size)
    }

    fun exportable(entries: List<Entry>) = entries.asSequence()
        .filter { it.scope == "manual" && valid(it.word, it.ru) }
        .map { it.word }.sortedBy { it.lowercase() }.toList()

    fun encode(words: List<String>): ByteArray {
        checkWords(words)
        return ("$MAGIC\t" + words.size + "\n" + words.joinToString("\n") + "\n").encodeToByteArray()
    }

    fun decode(input: InputStream): List<String> {
        val data = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            require(size > 0 && data.size() + size <= MAX_BYTES)
            data.write(buffer, 0, size)
        }
        val text = data.toByteArray().decodeToString(throwOnInvalidSequence = true)
            .removePrefix("\uFEFF").replace("\r\n", "\n").removeSuffix("\n")
        val lines = text.split('\n', limit = MAX_WORDS + 2)
        val words = lines.drop(1)
        require(lines.first() == "$MAGIC\t" + words.size)
        checkWords(words)
        return words
    }

    data class Change(val next: Entry, val previous: List<Entry>)

    /** Exact matches are skipped. Only a different manual spelling is a conflict. */
    fun preview(words: List<String>, entries: List<Entry>): List<Change> {
        checkWords(words)
        val byName = entries.filter { it.scope == "manual" }.groupBy { it.word.lowercase() }
        return words.mapNotNull { word ->
            val existing = byName[word.lowercase()].orEmpty()
            if (existing.any { it.word == word }) null
            else Change(Entry(word, ru.matches(word), "manual", 20), existing)
        }
    }
}
