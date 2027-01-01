package ru.lad.ime

/** Sentence boundaries and deletion-only Qwen edits. Keep in sync with desktop/lad/concise.py. */
internal object Concise {
    private val boundary = Regex("""[.!?…]+[»”"’')\]]*(?=\s|$)""")
    private val abbreviation = Regex("""(?i)(?:^|\s)(?:[a-zа-яё]|т\.е|т\.д|ул|стр|им|руб|тыс|млн|см|др|пр|гг|mr|mrs|ms|dr|prof|e\.g|i\.e)\.$""")
    private val quotes = Regex("""[«»“”„"]|(?<![\p{L}\p{N}])['‘]|['’](?![\p{L}\p{N}])""")
    private val guard = Regex("""(?i)[\x60@#_/\\=<>|{}\[\]]|https?:|www\.|\p{L}\.\p{L}""")
    private val meta = Regex("""(?:^|\s)(?:слов[оаеу]|словами|произнес[иу]|повтори|напиши|букв[аыу]|цитат[ауы]|частиц[ауы]|междомети[ея])(?:\s|,|$)""")
    private val word = Regex("""[\p{L}\p{N}_]+(?:[-‑’'][\p{L}\p{N}_]+)*""")
    private val lines = Regex("""[\r\n,;]+""")
    private val aside = listOf("собственно говоря", "короче говоря", "так сказать", "как говорится",
        "в общем-то", "это самое", "собственно", "скажем так", "так скажем",
        "как бы это сказать", "как это сказать", "как бы это выразиться", "you know", "i mean", "basically")
        .map { it.split(' ') }
    private val subject = setOf("я", "мы", "он", "она", "они", "мне", "нам", "i", "we", "he", "she", "they")
    private val stutter = subject + setOf("в", "на", "по", "для", "из", "про", "к", "хочу", "хотел", "хотела",
        "the", "a", "to", "for", "in", "on", "my")
    private val pause = setOf("um", "uh", "erm", "uhm", "umm", "uhh", "ээ", "эээ", "эм", "кхм")
    private val intent = setOf("хочу", "хотел", "хотела", "хотели", "думаю", "планирую", "собираюсь")
    private val restart = intent + setOf("нужно", "надо", "нужен", "нужна", "можем", "хотим", "будем", "буду",
        "могу", "можно", "мог", "могла", "хотелось", "собираемся", "want", "wanted", "need")
    private val returning = setOf("вернуться", "вернусь", "вернёмся", "вернемся", "вернись", "вернулись",
        "вернулся", "вернулась", "возвращаться", "возвращаемся", "возвращаюсь")
    private val ascend = setOf("подниматься", "подняться", "поднимаюсь", "поднимаемся", "поднялся", "поднялись",
        "поднялась", "поднимемся", "поднимусь")
    private val negative = setOf("не", "нет", "ни", "нельзя", "никогда", "никто", "ничего", "без", "not", "never", "no")
    private val subjects = setOf("я", "ты", "он", "она", "мы", "вы", "они")
    private val redundant = setOf("главная" to "суть", "главной" to "сути", "главную" to "суть",
        "главной" to "сутью", "совместно" to "вместе")
    private val clause = setOf("а", "но", "что", "чтобы", "как", "если", "когда", "где", "пока", "или", "хотя",
        "почему", "сколько", "потому", "который", "которая", "but", "when", "if", "because")
    private const val PROMPT = "<|im_start|>system\nСравни два варианта фразы. Сохранился ли смысл после сокращения? " +
        "Ответь только ДА или НЕТ. /no_think" +
        "<|im_end|>\n<|im_start|>user\nТекст: "
    private const val ASSISTANT = "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    private val continuation = Regex("""\s*(?:нет|ой|(?:а\s+)?(?:точнее|вернее)|ошибся|ошиблась|поправка)\b""", RegexOption.IGNORE_CASE)
    private const val REPAIR_PROMPT = "<|im_start|>system\nОтветь ДА, только если человек вначале сказал одно, тут же поправился и во втором варианте оставлено уточнение. " +
        "Например: «в семь, нет, в восемь» → «в восемь» — ДА. «денег нет, завтра будут» — НЕТ. " +
        "Точка перед «нет» или «ой» может обозначать паузу при оговорке. " +
        "Ответь только ДА или НЕТ. /no_think" +
        "<|im_end|>\n<|im_start|>user\nТекст: "

    /** Inclusive ranges in the original text. Whitespace and unfinished speech stay outside. */
    fun spans(text: String, final: Boolean, repairs: Boolean = false): List<IntRange> = buildList {
        var start = 0
        var scanned = 0
        var quoted = false
        for (end in boundary.findAll(text)) {
            val stop = end.range.last + 1
            if (quotes.findAll(text.substring(scanned, stop)).count() % 2 != 0) quoted = !quoted
            scanned = stop
            if (repairs && (continuation.matchesAt(text, stop) || Repairs.continuingRestart(text, start, stop))) continue
            if (quoted || end.value == "." &&
                abbreviation.containsMatchIn(text.substring(maxOf(start, stop - 16), stop))) continue
            while (start < stop && text[start].isWhitespace()) start++
            if (start < end.range.first) {
                add(start until stop)
                start = stop
            }
        }
        if (final) {
            var stop = text.length
            while (stop > start && text[stop - 1].isWhitespace()) stop--
            while (start < stop && text[start].isWhitespace()) start++
            if (start < stop) add(start until stop)
        }
    }

    /** Only these spans may be removed, even if the model asks for a rewrite. */
    private fun choices(words: List<String>, gaps: List<String>): Map<Int, Int> = buildMap {
        val n = words.size
        val affirmative = words.none { it in negative }
        for (i in words.indices) {
            val w = words[i]
            val prev = words.getOrNull(i-1).orEmpty()
            val after = words.getOrNull(i+1).orEmpty()
            val length = when {
                w in pause -> 1
                w == prev && w in stutter -> 1
                // Keep the first copy. Only accept unpunctuated, literal restarts.
                w in subject && after in restart -> (minOf(5, i, n-i-1) downTo 2).firstOrNull { size ->
                    val chunk = words.subList(i, i+size)
                    chunk == words.subList(i-size, i) &&
                        chunk.all { it !in negative && it !in clause && it.all(Char::isLetter) } &&
                        (i-size+1 until i+size).all { j -> gaps[j].all { it in " \t" } }
                } ?: 0
                w == "конечном" && prev == "в" && after == "итоге" -> 1
                // «В данный момент времени нет» refers to a lack of time.
                w == "времени" && affirmative && after in subjects && i+2 < n &&
                    (words.subList(maxOf(0, i-3), i) == listOf("в", "данный", "момент") ||
                        words.subList(maxOf(0, i-4), i) == listOf("в", "течение", "всего", "периода")) -> 1
                affirmative && w to after in redundant && gaps[i+1].isBlank() -> 1
                affirmative && w == "обратно" && prev in returning && gaps[i].isBlank() &&
                    (after.isEmpty() || after in setOf("домой", "в", "на", "к", "за", "из", "сюда", "туда")) -> 1
                affirmative && w == "вверх" && prev in ascend && gaps[i].isBlank() &&
                    (after.isEmpty() || after == "по" && words.getOrNull(i+2) in
                        setOf("лестнице", "ступеням", "ступенькам", "склону", "эскалатору")) -> 1
                w == "in" && after == "order" && words.getOrNull(i+2) == "to" -> 2
                w == "ну" && after in subject && i+2 < n && words[i+2] !in setOf("и", "же", "уж") -> 1
                (w == "как" || w == "типа") && prev in subject -> {
                    val j = i + if (w == "как") 2 else 1
                    if ((w == "типа" || after == "бы") && j < n && words[j] in intent) j-i else 0
                }
                i == 0 || ',' in gaps[i] -> aside.firstOrNull { parts ->
                    i+parts.size <= n && words.subList(i, i+parts.size) == parts && ',' in gaps[i+parts.size]
                }?.size ?: 0
                else -> 0
            }
            val stop = i+length
            if (length > 0 && (i until stop).all { j -> gaps[j].all { it in " \t," } } &&
                gaps[stop].all { it in (if (stop == n) " \t.!?…" else " \t,") }) put(i, length)
        }
    }

    private fun select(words: List<String>, choices: Map<Int, Int>, reply: String): Set<Int> {
        // Accept a cleaned sentence only when it is an exact subsequence with allowed gaps.
        val proposed = word.findAll(reply.lowercase()).map { it.value }.toList()
        if (proposed.isEmpty()) return emptySet()
        val skip = mutableSetOf<Int>()
        var i = 0
        var j = 0
        while (i < words.size) {
            if (words[i] == proposed.getOrNull(j)) {
                i++
                j++
            } else {
                val count = choices[i] ?: break
                skip.addAll(i until i+count)
                i += count
            }
        }
        if (i == words.size && j == proposed.size) return skip
        // The model sometimes names deletion spans. Do not apply ambiguous matches.
        skip.clear()
        for (line in reply.lowercase().split(lines)) {
            val parts = word.findAll(line).map { it.value }.toList()
            if (parts.isEmpty()) continue
            val match = choices.entries.singleOrNull { (k, n) -> words.subList(k, k+n) == parts } ?: return emptySet()
            skip.addAll(match.key until match.key+match.value)
        }
        return skip
    }

    /** Always reconstruct text from the source. No generated text is inserted. */
    fun revise(text: String, generate: (String, Int) -> String): String = revise(text, null, generate)

    fun revise(text: String, approved: MutableList<Repair>?, generate: (String, Int) -> String): String {
        if (quotes.containsMatchIn(text) || guard.containsMatchIn(text) ||
            meta.containsMatchIn(text.lowercase()) || Technical.looksLikeCode(text)) return text
        val base = Fillers.clean(text).ifBlank { text }
        if (base.isBlank() || text.length > 800) return base
        val tokens = mutableListOf<String>()
        val gaps = mutableListOf<String>()
        var end = 0
        for (m in word.findAll(base)) {
            gaps.add(base.substring(end, m.range.first))
            tokens.add(m.value)
            end = m.range.last + 1
        }
        gaps.add(base.substring(end))
        val words = tokens.map { it.lowercase() }
        val choices = choices(words, gaps)
        val skip = choices.entries.flatMap { (i, count) -> i until i+count }.toSet()
        val candidate = render(base, words, tokens, gaps, skip)
        if (approved != null && Repairs.find(text).isNotEmpty()) {
            val changes = Repairs.find(candidate)
            if (changes.isNotEmpty()) {
                val proposed = Repairs.render(candidate, changes, emptySet())
                val reply = try {
                    generate(REPAIR_PROMPT + text + "\nКороче: " + proposed + ASSISTANT, 6).trim()
                } catch (_: Exception) { return base }
                if (reply.lowercase().trimEnd('.', '!') !in setOf("да", "yes")) return text
                approved.addAll(changes)
                return candidate
            }
        }
        // Comparing identical strings would delay the next real edit on long dictations.
        if (candidate == text) return text
        val reply = try {
            generate(PROMPT + text + "\nКороче: " + candidate + ASSISTANT, 6).trim()
        } catch (_: Exception) { return base }
        if (reply.isEmpty() || reply.length > 1024) return base
        return when (reply.lowercase().trimEnd('.', '!')) {
            "да", "yes" -> candidate
            "нет", "no" -> text
            else -> render(base, words, tokens, gaps, select(words, choices, reply))
        }
    }

    private fun render(base: String, words: List<String>, tokens: List<String>, gaps: List<String>, skip: Set<Int>): String {
        if (skip.isEmpty() || words.size - skip.size < 2) return base
        if (skip.any { i ->
                tokens[i] != words[i] && !(i == 0 && tokens[i].drop(1) == words[i].drop(1) || tokens[i] == "I")
            }) return base
        return buildString(base.length) {
            append(gaps.first())
            var prev = -1
            for (i in tokens.indices) {
                if (i in skip) continue
                var token = tokens[i]
                when {
                    prev < 0 -> if (i > 0 && tokens.first().first().isUpperCase())
                        token = token.replaceFirstChar { it.uppercaseChar() }
                    i == prev+1 -> append(gaps[i])
                    else -> {
                        val comma = words[i] in clause && (prev+1..i).any { ',' in gaps[it] }
                        append(if (comma) ", " else " ")
                    }
                }
                append(token)
                prev = i
            }
            append(gaps.last())
        }
    }
}
