package ru.lad.ime

/** Optional formatting for one finished recording. Never reads or controls the editor. */
internal object SpokenTools {
    private fun pattern(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val protected = pattern("""[«»“”„"'‘’\x60@#_/\\=<>|{}\[\]]|https?:|www\.|[\p{L}\d]\.\p{L}""")
    private val meta = pattern(
        """\b(?:фраза|пример|команда|скажи|цитирую|слов[оаеу]|словами|произнес[иу]|повтори|напиши|""" +
            """букв[аыу]|цитат[ауы]|частиц[ауы]|междомети[ея])\b"""
    )
    private val termsMap = mapOf(
        "гит хаб" to "GitHub", "гит лаб" to "GitLab", "чат джи пи ти" to "ChatGPT",
        "чат gpt" to "ChatGPT", "chat gpt" to "ChatGPT", "open ai" to "OpenAI", "wi fi" to "Wi-Fi",
        "опен эй ай" to "OpenAI", "вай фай" to "Wi-Fi",
        "блю туз" to "Bluetooth", "блю тус" to "Bluetooth", "ю эс би" to "USB",
        "эй пи ай" to "API", "ай ти" to "IT", "джи пи эс" to "GPS", "эйч ди эм ай" to "HDMI",
        "гугл плей" to "Google Play", "эп стор" to "App Store", "ю туб" to "YouTube",
        "плей маркет" to "Play Маркет", "ай фон" to "iPhone", "ай пад" to "iPad",
        "мак бук" to "MacBook", "мак ос" to "macOS", "ай ос" to "iOS",
        "виндовс" to "Windows", "виндоус" to "Windows", "линукс" to "Linux",
        "телеграм" to "Telegram", "телеграмм" to "Telegram", "ват сап" to "WhatsApp"
    )
    private val spellings = termsMap.mapKeys { it.key.replace(" ", "") }
    private const val EDGE = """[\p{L}\p{N}_‑-]"""
    private val term = pattern("""(?<!$EDGE)(?:""" +
        termsMap.keys.joinToString("|") { it.replace(" ", """[ \t‑-]*""") } + """)(?!$EDGE)""")
    private val separator = Regex("""[ \t‑-]+""")
    // ASR sometimes drops the pause between an edit and «начни новый абзац».
    private val command = pattern(
        """(?:клавдия[, ]+)?(?:((?:удали|убери) последнее предложение)|""" +
            """(?:начни )?новый абзац|замени (?:слово )?([а-яёa-z]{2,32}) на ([а-яёa-z]{2,32}))""" +
            """([, ]+начни новый абзац)?[.!]?"""
    )
    private val days = setOf("понедельник", "вторник", "среду", "четверг", "пятницу", "субботу", "воскресенье")
    private val dayPrep = pattern("""\bво? $""")
    private val topic = pattern(
        """(?:теперь (?:о|об|про|перейд[её]м)|что касается|по поводу|кстати|другой вопрос|""" +
            """следующий (?:пункт|вопрос)|во[- ]вторых|в[- ]третьих|кроме того|подвед[её]м итог[и]?|""" +
            """таким образом|в заключение|итак|отдельно (?:о|про)|ещ[её] (?:одно|момент))\b"""
    )
    private val listStart = pattern(
        """(купи(?:те|ть)?|надо купить|нужно купить|список покупок|список дел|в магазин[е]? за|""" +
            """список задач|нужно взять|возьми(?:те)?|нам нужно купить|в список покупок)[:,]?\s+(.+?)([.!]?)"""
    )
    private val shopping = ("молоко хлеб яйца сыр масло сахар соль муку рис гречку овсянку воду овощи " +
        "лук чеснок картошку картофель помидоры огурцы перец морковь капусту яблоки бананы " +
        "груши апельсины фрукты лимоны зелень курицу мясо рыбу фарш творог сметану кефир " +
        "кофе чай сок сливки йогурт макароны печенье шоколад конфеты колбасу сосиски " +
        "мыло шампунь салфетки бумагу порошок корм батарейки").split(' ').toSet()
    private val clause = pattern("""\b(?:что|чтобы|если|как|но|или|не|потом|пока|когда|а|затем|либо|для|и ещё)\b""")
    private val numbers = listOf("первое", "второе", "третье", "четвертое", "пятое")
    private val ordinal = pattern("""(?:^|[,;]\s+|\s+)(первое|второе|третье|четв[её]ртое|пятое)(?:[,.:]| [—–-])?\s+""")
    private val whitespace = Regex("""\s+""")
    private val itemSeparator = pattern("""\s*(?:;|(?<![0-9]),|,(?![0-9]))\s*|\s+и\s+""")

    private fun initial(text: String) = text.replaceFirstChar(Char::uppercaseChar)
    private class Part(val gap: String, var text: String)

    /** Only replace an unambiguous whole word in this recording. */
    private fun replace(parts: List<Part>, old: String, new: String): Boolean {
        if (old.equals(new, ignoreCase = true)) return false
        val pattern = pattern("""(?<!$EDGE)""" + Regex.escape(old) + """(?!$EDGE)""")
        val (part, word) = parts.asSequence().flatMap { part ->
            pattern.findAll(part.text).map { part to it }
        }.singleOrNull() ?: return false
        var prefix = part.text.substring(0, word.range.first)
        if (old.lowercase() in days && new.lowercase() in days) {
            val prep = if (new.lowercase() == "вторник") "во " else "в "
            prefix = dayPrep.replace(prefix) { if (it.value.first().isUpperCase()) initial(prep) else prep }
        }
        val value = if (word.value.first().isUpperCase()) initial(new) else new
        part.text = prefix + value + part.text.substring(word.range.last + 1)
        return true
    }

    private fun commands(text: String): String {
        val parts = mutableListOf<Part>()
        var cursor = 0
        var paragraph = false
        for (range in Concise.spans(text, true)) {
            val gap = text.substring(cursor, range.first)
            val sentence = text.substring(range)
            cursor = range.last + 1
            val action = command.matchEntire(sentence)
            if (parts.isNotEmpty() && action != null) {
                if (action.groups[2] != null) {
                    if (replace(parts, action.groupValues[2], action.groupValues[3])) {
                        paragraph = paragraph || action.groups[4] != null
                        continue
                    }
                } else {
                    val delete = action.groups[1] != null
                    if (delete) parts.removeAt(parts.lastIndex)
                    paragraph = !delete || action.groups[4] != null && parts.isNotEmpty()
                    continue
                }
            }
            val before = if (paragraph) "\n\n" else if (parts.isNotEmpty() || range.first == gap.length) gap else ""
            parts.add(Part(before, if (paragraph) initial(sentence) else sentence))
            paragraph = false
        }
        return parts.joinToString("") { it.gap + it.text } + if (paragraph) "\n\n" else text.substring(cursor)
    }

    private fun asList(sentence: String): String {
        val intro = listStart.matchEntire(sentence)
        if (intro != null) {
            val body = intro.groupValues[2]
            if (clause.containsMatchIn(body) || body.any { it in "?!:" }) return sentence
            // Split unpunctuated items only when every word is a familiar shopping item.
            val words = body.split(whitespace).filterNot { it.equals("и", ignoreCase = true) }
            val items = if (words.all { it.lowercase() in shopping }) words else body.split(itemSeparator)
            if (items.size in 3..20 && items.all { it.isNotBlank() && it.split(whitespace).size <= 4 })
                return intro.groupValues[1] + ":\n• " + items.joinToString("\n• ") + intro.groupValues[3]
        }
        if (sentence.startsWith("первое", ignoreCase = true) || sentence.startsWith("первые — ", ignoreCase = true)) {
            // Resolve a misheard «первое» only with a sequence of following ordinals.
            val markers = ordinal.findAll("первое" + sentence.drop(6)).toList()
            val names = markers.map { it.groupValues[1].lowercase().replace('ё', 'е') }
            if (names.size in 3..5 && names == numbers.take(names.size)) {
                val items = markers.mapIndexed { i, m ->
                    sentence.substring(m.range.last + 1, markers.getOrNull(i + 1)?.range?.first ?: sentence.length).trim()
                }
                if (items.none { it.isBlank() }) return items.mapIndexed { i, item -> (i + 1).toString() + ". " + item }.joinToString("\n")
            }
        }
        return sentence
    }

    fun format(text: String, commands: Boolean = false, terms: Boolean = true,
               lists: Boolean = false, paragraphs: Boolean = false): String {
        if (text.isBlank() || (!commands && !terms && !lists && !paragraphs) ||
            Technical.looksLikeCode(text) || protected.containsMatchIn(text) ||
            meta.containsMatchIn(text.lowercase().replace("замени слово ", "замени "))) return text
        var value = if (commands && command.containsMatchIn(text)) commands(text) else text
        if (terms) value = term.replace(value) { spellings[separator.replace(it.value.lowercase(), "")] ?: it.value }
        if (!lists && !paragraphs) return value
        return buildString {
            var cursor = 0
            var size = 0
            var count = 0
            var wasList = false
            for (range in Concise.spans(value, true)) {
                var gap = value.substring(cursor, range.first)
                val sentence = value.substring(range)
                cursor = range.last + 1
                val item = if (lists) asList(sentence) else sentence
                val isList = item != sentence
                if ('\n' in gap || '\r' in gap) {
                    size = 0
                    count = 0
                } else if (count > 0 && (isList || wasList || paragraphs &&
                    (topic.matchesAt(sentence, 0) || size >= 500 || count >= 5 || count >= 3 && size >= 240))) {
                    gap = "\n\n"
                    size = 0
                    count = 0
                }
                append(gap)
                append(item)
                size += sentence.length
                count++
                wasList = isList
            }
            append(value.substring(cursor))
        }
    }
}
