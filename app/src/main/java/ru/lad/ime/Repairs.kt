package ru.lad.ime

import java.time.YearMonth

/** Both choices replace [start, end) in the same original UTF-16 transcript. */
internal data class Repair(val start: Int, val end: Int, val before: String, val after: String)

/** Explicit Russian self-corrections. Keep in sync with desktop/lad/repairs.py. */
internal object Repairs {
    private fun pattern(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private const val WORD = """[\p{L}\p{N}_]"""
    private val marker = pattern(
        """(?<!$WORD)(?:ой[, \t]+нет|а[ \t]+(?:точнее|вернее)|нет|ой|точнее|вернее|""" +
            """ошибся|ошиблась|поправка)(?!$WORD)"""
    )
    private val guard = pattern(
        """[«»“”„"'‘’\x60@#_/\\=<>|{}\[\]+]|https?:|www\.|\p{L}\.\p{L}|""" +
            """\b(?:телефон$WORD*|номер$WORD*|сч[её]т$WORD*|реквизит$WORD*|карт[аыуе]|код$WORD*|""" +
            """парол$WORD*|паспорт$WORD*|инн|бик|снилс|пин|команд$WORD*|фраз$WORD*)\b"""
    )
    private val meta = pattern(
        """(?:^|\s)(?:слов[оаеу]|словами|произнес[иу]|повтори|напиши|букв[аыу]|цитат[ауы]|частиц[ауы]|междомети[ея])(?:\s|,|$)"""
    )
    private val negative = pattern(
        """\b(?:не|ни|если|либо|или|иначе|кроме|без|нельзя|нет|разве|вряд|может|""" +
            """допустим|например|вместо|ли|только)\b"""
    )
    private val tail = pattern(
        """^[ \t,–—-]*(?:(?:уже|зато|ещё|еще|точно|вроде)[ \t]+)?""" +
            """(?:да|нет|есть|будет|будут|было|были|буду|тоже|также|не|ни|либо|или|""" +
            """если|тогда|ли|может|раз[ауы]?|человек$WORD*|рубл$WORD*)\b"""
    )
    private const val BEFORE = " \t,.…–—-"
    private const val AFTER = " \t,:–—-"
    private const val PREP = """(?<prep>в|во|на)[ \t]+"""
    private const val DAYS = "(?:понедельник|вторник|среду|четверг|пятницу|субботу|воскресенье)"
    private const val RELATIVE = "(?:сегодня|завтра|послезавтра|вчера|позавчера)"
    private val months = "января февраля марта апреля мая июня июля августа сентября октября ноября декабря".split(' ')
    private val hours = "ноль час два три четыре пять шесть семь восемь девять десять одиннадцать двенадцать".split(' ')
    private val clock = """(?<h>[01]?[0-9]|2[0-3]|один|""" + hours.joinToString("|") +
        """)(?::(?<min>[0-5][0-9])|(?:[ \t]+час(?:а|ов)?)?(?:[ \t]+(?<period>утра|дня|вечера|ночи))?)"""
    private val date = """(?<day>0?[1-9]|[12][0-9]|3[01])(?:\.(?<mo>0[1-9]|1[0-2])""" +
        """(?:\.(?<year>(?:19|20)[0-9]{2}))?|[ \t]+(?<month>""" + months.joinToString("|") + "))"
    private const val UNIT = """(?<n>[1-9][0-9]{0,5})[ \t]+(?<unit>тысяч(?:и|а)?(?:[ \t]+рублей)?|""" +
        """рублей|рубля|рубль|евро|долларов|кг|граммов|метров|км|литров|минут|дней|штук)"""

    private const val COLOR = """(?:красн|син|зел[её]н|бел|ч[её]рн|голуб|ж[её]лт|оранжев|розов|сер|фиолетов|""" +
        """коричнев|бежев|бирюзов|бордов|золот|серебрист)(?<ending>ый|ий|ой|ая|яя|ое|ее|ые|ие|""" +
        """ую|юю|ого|его|ому|ему|ым|им|ых|их|ом|ем|ыми|ими|ей)"""
    private val soft = "ий яя ее ие юю его ему им их ем ими ей".split(' ')
        .zip("ый ая ое ые ую ого ому ым ых ом ыми ой".split(' ')).toMap()
    private val recipient = pattern(
        """\b(?:отправь|отправить|отправлю|отправим|перешли|передай|скинь|пришли|покажи|""" +
            """позвони|позвоню|позвонить|скажи|ответь|сообщи|подари|пригласи|зови|позови|""" +
            """встреть|вызови|предупреди|для|с|к)[ \t]+$"""
    )
    private val familiar = ("саше маше лене кате диме коле оле ане ване пете мише наташе свете юле никите " +
        "андрею алексею александру сергею дмитрию максиму ивану петру елене анне марии " +
        "ирине ольге маме папе брату сестре другу подруге").split(' ').toSet()
    private const val RESTART = """(?:(?:хотя|ой|стоп)[, \t]+)?(?:нет[, \t]+)?(?:давай(?:те)? по[- ]другому|""" +
        """переформулирую|скажу иначе|лучше так|начну заново|давай(?:те)? сначала)"""
    private const val LEAD = """(?:я )?(?:хотел[аи]?|хочу|собирался|собиралась|хотелось бы) """ +
        """(?:(?:тебе|вам|у тебя|у вас) )?(?:сказать|спросить|уточнить|предложить|написать)""" +
        """(?: (?:тебе|вам|у тебя|у вас))?(?:,? (?:что|как|когда|почему|может))?"""
    private val reframe = pattern(LEAD + """[,.…–— \t]+""" + RESTART + """[,.:…–— \t]+([а-яё][^.!?…\n\r]{3,180}[.?!…]*)""")
    private val again = pattern("""[ \t]*""" + RESTART + """\b""")
    private val afterAgain = pattern(LEAD + """[,.…–— \t]+""" + RESTART + """[. …]+$""")

    /** ASR can put a stop before or after a mid-sentence restart. */
    fun continuingRestart(text: String, start: Int, stop: Int): Boolean =
        again.matchesAt(text, stop) ||
            stop - start < 160 && afterAgain.matches(text.substring(start, stop).trimStart())

    private enum class Kind { DAY, RELATIVE, DATE, TIME, AMOUNT, COLOR, RECIPIENT }
    private class Rule(val kind: Kind, expression: String) {
        val left = pattern("""(?<![\p{L}\p{N}_.:,+-])$expression\z""")
        val right = pattern("""^$expression(?![\p{L}\p{N}_:-]|[.,][0-9])""")
    }
    private val rules = listOf(
        Rule(Kind.DAY, PREP + DAYS), Rule(Kind.RELATIVE, RELATIVE),
        Rule(Kind.DATE, "(?:$PREP)?" + date), Rule(Kind.TIME, PREP + clock), Rule(Kind.AMOUNT, UNIT),
        Rule(Kind.COLOR, COLOR), Rule(Kind.RECIPIENT, "[а-яё]{3,25}")
    )

    private val schedule = pattern(
        """\b(?:встреч$WORD*|встретимся|нач[ан]$WORD*|приду|приеду|созвон$WORD*|""" +
            """позвон$WORD*|завтра|сегодня|собрани$WORD*|будильник)\b"""
    )
    private val numberPrefix = pattern("""[0-9+\-−]\s*\z""")
    private val numberSuffix = pattern("""^\s+(?:руб$WORD*|доллар$WORD*|евро|[0-9])""")
    private val timeSuffix = pattern("""^[ \t]+$WORD""")

    private operator fun MatchResult.get(name: String) = groups[name]?.value.orEmpty()

    private fun validDate(m: MatchResult): Boolean {
        val month = m["mo"].toIntOrNull() ?: (months.indexOf(m["month"].lowercase()) + 1)
        val year = m["year"].toIntOrNull() ?: 2000
        return month in 1..12 && YearMonth.of(year, month).isValidDay(m["day"].toInt())
    }

    private fun hour(m: MatchResult, period: String): String? {
        val word = m["h"].lowercase()
        val h = word.toIntOrNull() ?: if (word == "один") 1 else hours.indexOf(word)
        if (h !in 1..12) return null
        val value = when (period.lowercase()) {
            "дня", "вечера" -> h % 12 + 12
            "ночи" -> h % 12
            else -> if (h == 12) return null else h
        }
        return m["prep"] + " " + value.toString().padStart(2, '0') + ":00"
    }

    private fun pair(kind: Kind, old: MatchResult, new: MatchResult,
                     context: String, remaining: String): Pair<String, String>? {
        var left = old.value
        var right = new.value
        if (kind == Kind.DAY || kind == Kind.TIME || kind == Kind.DATE) {
            fun prep(m: MatchResult) = m["prep"].lowercase().replace("во", "в")
            if (prep(old) != prep(new)) return null
        }
        when (kind) {
            Kind.RECIPIENT -> {
                if (!recipient.containsMatchIn(context) || left.equals(right, ignoreCase = true)) return null
                val names = listOf(left, right).all { name ->
                    name.first().isUpperCase() && name.drop(1).all { it.isLowerCase() } || name.lowercase() in familiar
                }
                return if (names) left to right else null
            }
            Kind.COLOR -> {
                fun form(m: MatchResult): String {
                    val ending = m["ending"].lowercase()
                    val color = m.value.lowercase()
                    if (ending == "ой" && (color.startsWith("голуб") || color.startsWith("золот"))) return "ый"
                    return soft[ending] ?: ending
                }
                if (form(old) != form(new)) return null
            }
            Kind.DATE -> {
                if (!validDate(old) || !validDate(new) || old["mo"].isEmpty() != new["mo"].isEmpty() ||
                    old["year"].isEmpty() != new["year"].isEmpty()) return null
            }
            Kind.AMOUNT -> {
                // Never change the unit or just one group of a longer number.
                if (!old["unit"].equals(new["unit"], ignoreCase = true) ||
                    numberPrefix.containsMatchIn(context) || numberSuffix.containsMatchIn(remaining)) return null
            }
            Kind.TIME -> {
                if (old["min"].isEmpty() != new["min"].isEmpty()) return null
                if (new["min"].isNotEmpty()) {
                    if (old["h"].toIntOrNull() == null || new["h"].toIntOrNull() == null) return null
                } else if (new["period"].isNotEmpty()) {
                    left = hour(old, old["period"].ifEmpty { new["period"] }) ?: return null
                    right = hour(new, new["period"]) ?: return null
                } else if (old["period"].isNotEmpty() ||
                    (!right.contains("час", ignoreCase = true) && !schedule.containsMatchIn(context)) ||
                    timeSuffix.containsMatchIn(remaining)) return null
            }
            else -> Unit
        }
        if (left.equals(right, ignoreCase = true)) return null
        return left to right.replaceFirstChar { if (left.first().isUpperCase()) it.uppercaseChar() else it.lowercaseChar() }
    }

    fun find(text: String): List<Repair> {
        if (guard.containsMatchIn(text) || meta.containsMatchIn(text) || Technical.looksLikeCode(text)) return emptyList()
        // Only abandon an unfinished introduction, keeping a verbatim undo option.
        val restart = reframe.matchEntire(text)?.groupValues?.get(1)
        if (restart != null && restart.any(Char::isWhitespace))
            return listOf(Repair(0, text.length, text, restart.replaceFirstChar(Char::uppercaseChar)))
        if (!marker.containsMatchIn(text)) return emptyList()
        val result = mutableListOf<Repair>()
        for (cue in marker.findAll(text)) {
            // Limit each search to the immediate neighbourhood, even on a long recording.
            val start = maxOf(0, cue.range.first - 96)
            val end = cue.range.last + 1
            val left = text.substring(start, cue.range.first).trimEnd { it in BEFORE }
            val chunk = text.substring(end, minOf(text.length, end + 96))
            val right = chunk.trimStart { it in AFTER }
            if (left.isEmpty() || right.isEmpty() || start + left.length == cue.range.first || right == chunk) continue
            // «В среду нет, в пятницу свободен» describes availability.
            if (cue.value.equals("нет", ignoreCase = true) &&
                text.substring(start + left.length, cue.range.first).isBlank() &&
                chunk.take(chunk.length - right.length).isNotBlank()) continue
            for (rule in rules) {
                val old = rule.left.find(left) ?: continue
                val new = rule.right.find(right) ?: break
                val a = start + old.range.first
                val b = end + chunk.length - right.length + new.range.last + 1
                val stop = result.lastOrNull()?.end ?: 0
                if (a < stop) break
                val context = text.substring(maxOf(stop, a - 180), a).takeLastWhile { it !in ".!?…;\r\n" }
                val remaining = text.substring(b, minOf(text.length, b + 96))
                if (negative.containsMatchIn(context) || tail.containsMatchIn(remaining) ||
                    marker.matchesAt(remaining.trimStart { it in BEFORE }, 0) || marker.containsMatchIn(context)) break
                val (before, after) = pair(rule.kind, old, new, context, remaining) ?: break
                result.add(Repair(a, b, before, after))
                break
            }
        }
        return result
    }

    /** Rebuild from the same source every time, so edits never invalidate later offsets. */
    fun render(text: String, repairs: List<Repair>, reverted: Set<Int>): String = buildString(text.length) {
        var cursor = 0
        for ((index, change) in repairs.withIndex()) {
            append(text, cursor, change.start)
            append(if (index in reverted) change.before else change.after)
            cursor = change.end
        }
        append(text, cursor, text.length)
    }
}
