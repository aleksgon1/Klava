package ru.lad.ime

/** Conservative edits to a completed recognition result, never to an editor buffer. */
internal object Fillers {
    private val boundary = Regex("""[.!?…]+(?=\s|$)|[\r\n]+""")
    private val word = Regex("""[\p{L}\p{M}\p{N}_]+(?:[-‑’'][\p{L}\p{M}\p{N}_]+)*""")
    private val pause = Regex("""(?:э(?:[-‑]?э)+|э+(?:[-‑]?м)+|м(?:[-‑]?м){2,})""")
    private val protected = Regex("""[«»“”„"'‘’\x60@#_/\\=<>|{}\[\]]|https?:|www\.|[\p{L}\d]\.\p{L}""")
    private val meta = Regex("""(?:^|\s)(?:слов[оаеу]|словами|произнес[иу]|повтори|напиши|букв[аыу]|цитат[ауы]|частиц[ауы]|междомети[ея])(?:\s|,|$)""")
    private val openings = setOf("я", "мы", "мне", "нам", "сегодня", "завтра", "вчера", "сейчас", "хочу", "хотел", "хотела", "давайте")
    private val hesitant = setOf("я", "мы", "мне", "нам", "он", "она", "они")
    private val emphasis = setOf("и", "а", "же", "уж", "да", "нет", "что", "как", "зачем", "почему", "ладно", "вот", "тогда")
    private val clause = setOf("что", "но", "а", "или", "когда", "где", "если", "чтобы", "потому", "который", "которая", "как", "почему", "сколько", "зачем", "пока", "хотя")
    private val intent = setOf("хочу", "хотел", "хотела", "хотели", "думаю", "думаем", "планирую", "собираюсь")

    fun clean(text: String): String {
        if (text.none { it in 'А'..'я' || it == 'ё' || it == 'Ё' } ||
            protected.containsMatchIn(text.lowercase()) || Technical.looksLikeCode(text)) return text
        return buildString(text.length) {
            var start = 0
            for (end in boundary.findAll(text)) {
                append(sentence(text.substring(start, end.range.first)))
                append(end.value)
                start = end.range.last + 1
            }
            append(sentence(text.substring(start)))
        }
    }

    private fun sentence(s: String): String {
        if (meta.containsMatchIn(s.lowercase())) return s
        val tokens = word.findAll(s).toList()
        if (tokens.size < 2) return s
        val w = tokens.map { it.value.lowercase() }
        val skip = BooleanArray(w.size)
        fun gap(i: Int) = s.substring(if (i == 0) 0 else tokens[i-1].range.last + 1,
            if (i == w.size) s.length else tokens[i].range.first)
        val gaps = (0..w.size).map(::gap)
        fun simple(i: Int) = gaps[i].all { it in " \t," }
        fun comma(i: Int) = ',' in gaps[i]
        var first = 0
        for (i in w.indices) {
            while (first < i && skip[first]) first++
            if (skip[i] || !simple(i) || !simple(i+1)) continue
            val a = w[i]
            val b = w.getOrNull(i+1) ?: ""
            val c = w.getOrNull(i+2) ?: ""
            val prev = w.getOrNull(i-1)
            val initial = first == i
            val aside = !initial && comma(i) && comma(i+1)
            if (pause.matches(a)) {
                // Preserve a measurement, a standalone reaction and spelled-out terms.
                if ((a[0] != 'м' || w.size > 2 && prev?.lastOrNull()?.isDigit() != true) &&
                    !tokens[i].value.all { it.isUpperCase() })
                    skip[i] = true
                continue
            }
            if (b.isEmpty()) continue
            val lead = initial && comma(i+1) && b !in emphasis && c.isNotEmpty()
            val d = w.getOrNull(i+3) ?: ""
            when (a) {
                "я", "мы" -> skip[i] = initial && (b == a && c in intent && !comma(i+2) ||
                    pause.matches(b) && c == a && simple(i+2) && d in intent)
                "ну" -> {
                    val beforeIntent = b == "вот" && c in hesitant && d in intent && simple(i+2)
                    val beforeIntro = b == "в" && c == "общем" && d in openings && comma(i+3)
                    val beforePause = pause.matches(b) && c in openings && d.isNotEmpty() && simple(i+2)
                    val beforeStatement = b in openings && c.isNotEmpty() &&
                        (comma(i+1) || c !in emphasis || c == "вот" && d in intent)
                    skip[i] = aside && b !in emphasis && b != "не" ||
                        initial && (beforeStatement || beforeIntent || beforeIntro || beforePause ||
                            comma(i+1) && b == "короче" && comma(i+2))
                    if (initial && beforeIntent) skip[i+1] = true
                }
                "короче" -> skip[i] = b != "чем" && (lead || aside ||
                    initial && b in hesitant && c in intent)
                "значит" -> skip[i] = aside && prev in hesitant && b !in clause && b != "не"
                "типа" -> skip[i] = aside && prev in hesitant && b != "не"
                "вот" -> skip[i] = prev in hesitant && !comma(i) &&
                    (b in intent || (b == "короче" && comma(i+1) && comma(i+2)))
                "как", "в" -> {
                    val filler = a == "как" && b == "бы" && prev in hesitant ||
                        a == "в" && b == "общем" && (initial || prev in hesitant)
                    if (filler && !comma(i+1) && simple(i+2) && comma(i+2) &&
                        (initial || comma(i)) && c.isNotEmpty() && c != "не" && c !in clause) {
                        skip[i] = true
                        skip[i+1] = true
                    }
                }
            }
        }
        val kept = w.indices.filterNot { skip[it] }
        if (kept.isEmpty() || kept.size == w.size ||
            kept.none { i -> w[i].any { it in 'а'..'я' || it == 'ё' } && !pause.matches(w[i]) }) return s
        return buildString(s.length) {
            append(gaps[0])
            var last = -1
            for (i in kept) {
                if (last >= 0) {
                    if (i == last+1) append(gaps[i])
                    else if (w[i] in clause && (last+1..i).any(::comma)) append(", ")
                    else append(' ')
                }
                val spelling = tokens[i].value
                if (last == -1 && i > 0 && tokens.first().value.first().isUpperCase() &&
                    spelling.all { it in 'а'..'я' || it == 'ё' }) append(spelling.replaceFirstChar { it.uppercaseChar() })
                else append(spelling)
                last = i
            }
            append(gaps.last())
        }
    }
}
