package ru.lad.ime

import java.io.InputStream

internal class PredictEmoji(open: (String) -> InputStream) {
    private data class Icon(val glyph: String, val group: String, val keywords: String)
    private val icons = open("predict/emoji.tsv").bufferedReader(Charsets.UTF_8).useLines { rows ->
        rows.map { row ->
            val (glyph, group, words) = row.split('\t', limit = 3)
            Icon(glyph, group, words)
        }.toList()
    }
    val categories = icons.map { it.group }.distinct()
    private val heart = "❤️"
    private val endings = linkedMapOf(
        "день рождения" to "🎂", "днем рождения" to "🎂", "happy birthday" to "🎂",
        "с новым годом" to "🎄", "happy new year" to "🎉", "поздравляю" to "🎉",
        "congratulations" to "🎉", "доброе утро" to "☀️", "good morning" to "☀️",
        "спокойной ночи" to "🌙", "good night" to "🌙", "я тебя люблю" to heart,
        "люблю тебя" to heart, "love you" to heart, "спасибо" to "🙏", "thank you" to "🙏",
        "hi" to "👋", "hello" to "👋", "привет" to "👋", "пока" to "👋", "bye" to "👋",
        "класс" to "👍", "отлично" to "👍", "great" to "👍", "кофе" to "☕", "coffee" to "☕"
    )
    private val separators = Regex("[^а-яa-z]+")

    fun hint(context: String): String? {
        val tail = " " + separators.replace(context.takeLast(100).lowercase().replace('ё', 'е'), " ").trim()
        return endings.entries.firstOrNull { tail.endsWith(" " + it.key) }?.value
    }

    fun find(raw: String): List<String> {
        if (raw in categories) return icons.filter { it.group == raw }.map { it.glyph }
        val query = raw.trim().lowercase().replace('ё', 'е')
        if (query.isBlank()) return icons.map { it.glyph }
        val pieces = query.split(' ').filter { it.isNotEmpty() }
        val direct = ArrayList<String>()
        val others = ArrayList<String>()
        endings[query]?.let { direct.add(it) }
        for (icon in icons) {
            if (icon.glyph == raw || icon.keywords.contains(query)) direct.add(icon.glyph)
            else if (pieces.size > 1 && pieces.all { it in icon.keywords }) others.add(icon.glyph)
        }
        return (direct + others).distinct()
    }
}

