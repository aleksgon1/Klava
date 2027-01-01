package ru.lad.ime

import kotlin.math.abs
import kotlin.math.min

data class KeysConfig(
    val ru: Boolean = true,
    val shift: Boolean = false,
    val caps: Boolean = false,
    val secure: Boolean = false,
    val kind: String = "text",
    val mode: String = "normal",
    val digits: Boolean = true,
    val hints: Boolean = true,
    val haptic: Boolean = true,
    val trail: Boolean = true,
    val trailColor: Int = 0xFF00887D.toInt(),
    val dynamic: Boolean = true,
    val swipe: Boolean = true,
    val globe: String = "left",
    val compact: Boolean = false,
    val rowDp: Int = 50,
    val gapDp: Int = 72,
    val holdMs: Int = 350,
    val langDp: Int = 32,
    val enter: String = "↵",
    val signed: Boolean = false,
    val decimal: Boolean = false,
    val flow: Boolean = false,
    val adapt: Boolean = false
) {
    internal val pad get() = kind == "number" || kind == "phone"
    internal val upper get() = shift || caps
}

internal data class Face(
    val value: String,
    val title: String = value,
    val weight: Float = 1f,
    val options: List<String> = emptyList()
) {
    val command get() = value.length > 1 && value.startsWith(':')
    val letter get() = value.singleOrNull()?.isLetter() == true
    val digit get() = value.singleOrNull()?.isDigit() == true

    fun description(c: KeysConfig): String = when (value) {
        ":abc" -> "К буквам"
        ":123" -> "Цифры и знаки"
        ":more" -> "Другая страница знаков"
        ":dismiss" -> "Закрыть меню"
        ":space" -> if (c.ru) "Пробел, русский" else "Пробел, английский"
        ":lang" -> if (c.ru) "Перейти на английский" else "Перейти на русский"
        ":shift" -> when {
            c.caps -> "Фиксация заглавных включена"
            c.shift -> "Заглавная буква"
            else -> "Смена регистра"
        }
        ":del" -> "Удалить слева"
        ":enter" -> if (title == "↵") "Ввод" else title
        "." -> "Точка"
        "," -> "Запятая"
        "'" -> "Апостроф"
        "`" -> "Обратный апостроф"
        "~" -> "Тильда"
        "\\" -> "Обратная косая черта"
        "/" -> "Косая черта"
        ":" -> "Двоеточие"
        ";" -> "Точка с запятой"
        else -> title
    }
}

internal data class Zone(
    val key: Face,
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val hasMic: Boolean = false
) {
    val width get() = right - left
    val height get() = bottom - top
    val x get() = (left + right) * .5f
    val y get() = (top + bottom) * .5f
    fun contains(px: Float, py: Float) = px >= left && px < right && py >= top && py < bottom
}

internal object KeysLayout {
    private const val digits = "1234567890"
    private val alternatives = mapOf(
        'е' to "ё", 'ь' to "ъ", 'ё' to "е", 'ъ' to "ь",
        'a' to "áàäâãåæ", 'e' to "éèëê", 'i' to "íìïî", 'o' to "óòöôõøœ",
        'u' to "úùüû", 'y' to "ýÿ", 'n' to "ñ", 'c' to "ç", 's' to "ß",
        '#' to "№", '@' to "~`", '₽' to "$€£¥₸₴₹", '$' to "₽€£¥₸₴₹",
        '.' to "?!…:;", ',' to "!?;:", '-' to "—–−", '+' to "±",
        '/' to "\\÷", '!' to "¡", '?' to "¿", '%' to "‰", '=' to "≈≠≤≥",
        '"' to "«»“”„", '\'' to "’‘`", '(' to "[{<", ')' to "]}>",
        '1' to "¹½⅓¼", '2' to "²⅔", '3' to "³¾", '0' to "°"
    )

    fun rows(c: KeysConfig, page: Int): List<List<Face>> {
        val lang = if (c.ru) "RU" else "EN"
        val del = Face(":del", "⌫", 1.35f)
        val enter = Face(":enter", c.enter, 1.52f)
        val abc = Face(":abc", if (c.ru) "АБВ" else "ABC", 1.4f)
        val globe = Face(":lang", "◎", 1.08f)
        val display = { text: String ->
            if (c.upper && page == 0) text.single().uppercaseChar().toString() else text
        }
        fun char(ch: Char, other: Char? = null): Face {
            val opts = if (c.secure) emptyList() else {
                val extra = alternatives[ch].orEmpty()
                // The digit is still available when the number row is hidden.
                val options = if (ch == 'е' || ch == 'ь') extra + (other ?: "")
                    else (other?.toString() ?: "") + extra
                options.toList().distinct().map { display(it.toString()) }
            }
            return Face(display(ch.toString()), options = opts)
        }
        fun line(chars: String, extras: String = "") =
            chars.mapIndexed { i, ch -> char(ch, extras.getOrNull(i)) }
        if (c.pad) {
            val phone = c.kind == "phone"
            return listOf(
                line("123") + (if (phone) listOf(Face("+")) else emptyList()),
                line("456") + (if (phone) listOf(Face("*")) else emptyList()),
                line("789") + (if (phone) listOf(Face("#")) else emptyList()),
                buildList {
                    if (!phone && c.signed) add(Face("-"))
                    add(Face("0", weight = if (phone) 2f else 1f))
                    if (!phone && c.decimal) add(Face("."))
                    add(del.copy(weight = 1f))
                    add(enter.copy(weight = 1f))
                }
            )
        }
        val out = mutableListOf<List<Face>>()
        if (page == 0) {
            val small = c.compact && !c.secure
            val leading = when {
                !c.ru -> listOf(char('`', '~'))
                small -> emptyList()
                else -> listOf(char('ё', '~'))
            }
            if (c.digits) out.add(leading + line(digits))
            val beforeLetters = if (c.digits) emptyList() else leading
            if (c.kind == "code") out.add(line("()[]{}_'\"=;"))
            val shift = Face(":shift", "⇧", 1.25f)
            if (c.ru) {
                out.add(beforeLetters + line(if (small) "йцукенгшщзх" else "йцукенгшщзхъ", digits + "[]"))
                out.add(line("фывапролджэ", "@#₽%&-+()!?"))
                out.add(listOf(shift) + line("ячсмитьбю", "*/=:;_\"<>") + del)
            } else {
                out.add(beforeLetters + line("qwertyuiop", digits))
                out.add(line("asdfghjkl'", "@#$%&-+()"))
                out.add(listOf(shift) + line("zxcvbnm", "*/=:;_?") + del)
            }
        } else {
            out.add(line(digits))
            val more = Face(":more", if (page == 1) "=<" else "1/2", 1.4f)
            if (page == 1) {
                out.add(line("@#№₽%&-+()"))
                out.add(line("!?/\\:;'\"_="))
                out.add(listOf(more) + line("~`*[]{}") + del)
            } else {
                out.add(line("$€£¥₸₴₹°^|"))
                out.add(line("«»“”’…—–<>"))
                out.add(listOf(more) + line("×÷±≈≠≤≥") + del)
            }
        }
        out.add(buildList {
            add(if (page == 0) Face(":123", "123", 1.48f) else abc)
            val showGlobe = c.globe != "hidden" || c.secure
            if (showGlobe && c.globe != "right") add(globe)
            add(char(','))
            val address = c.kind == "email" || c.kind == "url"
            if (address) add(Face("@"))
            add(Face(":space", lang, if (address) 3.5f else 4.55f))
            if (address) add(Face("/"))
            if (showGlobe && c.globe == "right") add(globe)
            add(char('.'))
            add(enter)
        })
        return out
    }

    /** Position keys and hit boxes together. The middle of the split gap is never a key. */
    fun zones(c: KeysConfig, rows: List<List<Face>>, width: Float, height: Float, dp: Float): List<Zone> {
        if (width <= 0 || height <= 0 || rows.isEmpty()) return emptyList()
        val split = c.mode == "split" && !c.pad
        val hand = c.mode == "left" || c.mode == "right"
        val w = if (hand) min(width * .84f, 376f * dp) else width
        val start = if (c.mode == "right") width - w else 0f
        val gap = (c.gapDp * dp).coerceIn(0f, w * .35f)
        val half = (w - gap) / 2f
        val h = height / rows.size
        val result = ArrayList<Zone>(64)
        fun place(index: Int, keys: List<Face>, x: Float, span: Float, mic: Boolean) {
            val unit = span / keys.sumOf { it.weight.toDouble() }.toFloat()
            var left = x
            for ((i, k) in keys.withIndex()) {
                val right = if (i == keys.lastIndex) x + span else left + unit * k.weight
                result.add(Zone(k, left, h * index, right, h * (index + 1),
                    mic && !c.secure && k.value == ":space"))
                left = right
            }
        }
        for ((i, row) in rows.withIndex()) {
            if (!split) {
                place(i, row, start, w, true)
                continue
            }
            val space = row.indexOfFirst { it.value == ":space" }
            if (space >= 0) {
                val part = row[space].copy(weight = row[space].weight / 2f)
                place(i, row.take(space) + part, start, half, false)
                place(i, listOf(part) + row.drop(space + 1), start + half + gap, half, true)
            } else {
                val cut = (row.size + 1) / 2
                // Share both boundary letters, in their original order, on each half.
                // A digit row with a leading Ё is still a digit row at its split point.
                val overlap = if (row[cut - 1].letter && row.getOrNull(cut)?.letter == true) 1 else 0
                place(i, row.take(cut + overlap), start, half, false)
                place(i, row.drop(cut - overlap), start + half + gap, half, true)
            }
        }
        return result
    }

    fun tap(zones: List<Zone>, index: Int, x: Float, adjust: Boolean,
            prefer: (String, String) -> Boolean): String {
        val key = zones[index]
        if (!adjust || !key.key.letter) return key.key.value
        val left = x < key.x
        val next = zones.getOrNull(index + if (left) -1 else 1) ?: return key.key.value
        if (!next.key.letter || next.top != key.top) return key.key.value
        val edge = if (left) key.left else key.right
        val neighbor = if (left) next.right else next.left
        return if (edge == neighbor && abs(x - edge) < .15f * min(key.width, next.width) &&
            prefer(key.key.value.lowercase(), next.key.value.lowercase())) next.key.value else key.key.value
    }
}

/** Maps each logical letter to the physical copy closest to this particular swipe. */
internal class KeysSwipeGeometry(zones: List<Zone>) {
    val unit: Float
    private val first = linkedMapOf<Char, Pair<Float, Float>>()
    private val second = mutableMapOf<Char, Pair<Float, Float>>()

    init {
        val letters = zones.filter { it.key.letter }
        unit = if (letters.isEmpty()) 1f else
            (letters.sumOf { it.width.toDouble() } / letters.size).toFloat().coerceAtLeast(1f)
        for (zone in letters) {
            val ch = zone.key.value.single().lowercaseChar()
            val center = zone.x / unit to zone.y / unit
            if (ch in first) second[ch] = center else first[ch] = center
        }
    }

    fun centers(points: List<TracePoint>): Map<Char, Pair<Float, Float>> {
        if (second.isEmpty() || points.isEmpty()) return first
        // A swipe can run across the other copy on its way to the opposite half.
        // Preserve endpoints inside the key before considering intermediate samples.
        fun distance(center: Pair<Float, Float>): Float {
            var closest = Float.POSITIVE_INFINITY
            for (i in points.indices) {
                val dx = center.first - points[i].x
                val dy = center.second - points[i].y
                val squared = dx * dx + dy * dy
                val endpoint = (i == 0 || i == points.lastIndex) && squared <= .25f
                closest = min(closest, if (endpoint) squared - 1f else squared)
            }
            return closest
        }
        val result = first.toMutableMap()
        for ((ch, right) in second) {
            if (distance(right) < distance(first.getValue(ch))) result[ch] = right
        }
        return SwipeCenters(result, first, second)
    }
}
