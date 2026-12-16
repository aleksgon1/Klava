package ru.lad.ime

import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.ln

private fun canonical(text: String) = text.lowercase().replace('’', '\'')
private fun normalizedE(text: String) = text.replace('ё', 'е')
private fun caseLike(word: String, source: String): String = when {
    source.length > 1 && source.all(Char::isUpperCase) -> word.uppercase()
    source.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar(Char::uppercaseChar)
    word == "i" -> "I"
    word.startsWith("i'") -> word.replaceFirstChar(Char::uppercaseChar)
    word == "android" -> "Android"
    else -> word
}

internal class PredictLexicon(
    open: (String) -> InputStream, code: String, val rows: List<String>,
    val swipeNet: SwipeNet? = null, map: ((String) -> ByteBuffer)? = null
) {
    val model = PredictModel(open("predict/$code.bin"))
    val forms = FormIndex.load(code, open, map)
    val alphabet = rows.joinToString("")
    private val counts = HashMap<String, Int>(if (code == "ru") 108000 else 76000)
    private val sorted: Array<String>
    private val byEnd = HashMap<Int, MutableList<String>>()
    private val x = IntArray(1200) { -10 }
    private val y = IntArray(1200) { -10 }
    val frequent: List<String>
    private val alternatives = HashMap<String, String>()

    init {
        val first = ArrayList<String>()
        fun load(asset: String) = open("predict/$asset").bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                val tab = line.indexOf('\t')
                val key = line.substring(0, tab)
                if (counts.putIfAbsent(key, line.substring(tab + 1).toInt()) != null) continue
                if (first.size < 4) first.add(key)
                if ('ё' in key) alternatives.putIfAbsent(normalizedE(key), key)
                if (key.length in 2..24 && key.all { it in alphabet }) {
                    val edge = edge(key.first(), key.last())
                    byEnd.getOrPut(edge) { ArrayList() }.add(key)
                }
            }
        }
        load("$code.tsv")
        load("$code.extra.tsv")
        frequent = first
        sorted = counts.keys.sorted().toTypedArray()
        rows.forEachIndexed { row, line ->
            val text = line.removePrefix("ё")
            text.forEachIndexed { column, ch ->
                x[ch.code] = column * 2 + (rows[0].length - text.length)
                y[ch.code] = row
            }
        }
        // Ё is to the left of 1, not on the same row as Я.
        if ('ё' in alphabet) { x['ё'.code] = 0; y['ё'.code] = -1 }
    }

    private fun edge(a: Char, b: Char) = (a.code shl 16) or b.code
    fun trajectories(a: Char, b: Char): List<String> = byEnd[edge(a, b)].orEmpty()
    fun frequency(key: String): Int = counts[key] ?: 0
    fun known(word: String): Boolean = counts.containsKey(word) || alternatives.containsKey(word) ||
        (forms?.frequency(word) ?: 0) > 0
    fun withYo(word: String): String? = alternatives[word]
    fun neighbors(a: Char, b: Char): Boolean {
        if (a !in alphabet || b !in alphabet) return false
        return abs(x[a.code] - x[b.code]) <= 2 && abs(y[a.code] - y[b.code]) <= 1
    }

    private fun start(key: String): Int {
        val i = sorted.binarySearch(key)
        return if (i >= 0) i else -i - 1
    }

    fun matching(prefix: String, consume: (String) -> Unit) {
        var i = start(prefix)
        while (i < sorted.size && sorted[i].startsWith(prefix)) consume(sorted[i++])
    }

    fun probable(prefix: String): Boolean {
        val index = start(prefix)
        return index < sorted.size && sorted[index].startsWith(prefix) || forms?.matching(prefix) == true
    }
}

/** Public requests carry all personal state. No learned word or context is cached here. */
class Predict(open: (String) -> InputStream, map: ((String) -> ByteBuffer)?) {
    constructor(open: (String) -> InputStream) : this(open, null)
    private val net = runCatching { open("predict/swipe.bin").use { SwipeNet(it) } }.getOrNull()
    private val russian = PredictLexicon(open, "ru", listOf("йцукенгшщзхъ", "фывапролджэ", "ёячсмитьбю"), net, map)
    private val english = PredictLexicon(open, "en", listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), net, map)
    private fun language(ru: Boolean) = if (ru) russian else english
    internal fun known(word: String, ru: Boolean) = language(ru).known(canonical(word))
    private val emoji = PredictEmoji(open)
    val categories: List<String> get() = emoji.categories
    fun emojis(query: String) = emoji.find(query)
    fun emojiHint(context: String): String? = emoji.hint(context)

    private class Choices {
        private val words = ArrayList<String>(4)
        private val values = ArrayList<Float>(4)
        fun add(word: String, score: Float) {
            if (values.size == 3 && values.last() >= score) return
            val old = words.indexOfFirst { it.equals(word, ignoreCase = true) }
            if (old >= 0) {
                if (values[old] >= score) return
                words.removeAt(old)
                values.removeAt(old)
            }
            val i = values.indexOfFirst { it < score }.let { if (it < 0) values.size else it }
            words.add(i, word)
            values.add(i, score)
            if (words.size > 3) { words.removeAt(3); values.removeAt(3) }
        }
        fun list(): List<String> = words.toList()
        fun bestWithMargin(gap: Float): String? =
            words.firstOrNull()?.takeIf { values.size < 2 || values[0] - values[1] >= gap }
    }

    private fun corrections(
        key: String, db: PredictLexicon, ctx: PredictModel.Context?, profile: String,
        suggestForms: Boolean = false,
        include: (String, Float) -> Unit
    ) {
        if (key.length !in 3..24 || key.any { it !in db.alphabet } || db.known(key)) return
        fun offer(w: String, bonus: Float) {
            var count = db.frequency(w)
            // Offer close spelling repairs for longer forms. Avoid probing
            // the mapped index for every possible arbitrary substitution.
            if (count == 0 && suggestForms && key.length >= 6 && bonus >= 1.2f) {
                count = db.forms?.frequency(w) ?: 0
            }
            if (count == 0 || w.length < 3) return
            val score = .35f * ln(count.toFloat()) + bonus + .32f * (ctx?.lift(w) ?: 0f) +
                .4f * profileWeight(w, profile)
            include(w, score)
        }
        for (i in 0..key.length) {
            val left = key.substring(0, i)
            val tail = key.substring(i)
            if (i < key.length) {
                val right = tail.substring(1)
                offer(left + right, if (key.getOrNull(i - 1) == key[i]) 1.75f else .6f)
                if (right.isNotEmpty() && right[0] != key[i])
                    offer(left + right[0] + key[i] + right.substring(1), 2.4f)
                for (ch in db.alphabet) if (ch != key[i])
                    offer(left + ch + right, if (db.neighbors(key[i], ch)) 1.2f else -.4f)
            }
            for (ch in db.alphabet) offer(left + ch + tail, .8f)
        }
    }

    fun correct(
        word: String, context: String, ru: Boolean, personal: Map<String, Int>, profile: String
    ): String? {
        if (profile == "code" || profile == "private" || word.length !in 4..24 ||
            word.drop(1).any { it.isUpperCase() } && !word.all { it.isUpperCase() } ||
            word.all { it.isUpperCase() } && word.length < 6 ||
            technical(context, word)) return null
        val key = canonical(word)
        val db = language(ru)
        if (key.any { it !in db.alphabet } || db.known(key) ||
            personal.any { canonical(it.key) == key && it.value >= 2 }) return null
        val ctx = if (context.isBlank()) null else db.model.infer(context)
        val choices = Choices()
        corrections(key, db, ctx, profile) { w, score ->
            if (db.frequency(w) >= (if (ru) 350 else 850)) choices.add(w, score)
        }
        val gap = if (ru) .85f else 1.05f
        val best = choices.bestWithMargin(gap) ?: return null
        if (word[0].isUpperCase() && context.isNotBlank() &&
            context.trimEnd().lastOrNull() !in listOf('.', '!', '?', '\n')) return null
        return caseLike(best, word)
    }

    fun suggest(
        prefix: String, context: String, ru: Boolean, personal: Map<String, Int>, profile: String
    ): List<String> {
        if (profile == "private" || profile == "code") return emptyList()
        val db = language(ru)
        val key = canonical(prefix)
        if (prefix.length > 30 || key.any { it !in db.alphabet && it !in "'-" } ||
            key.isNotEmpty() && technical(context, prefix)) return emptyList()
        val ctx = if (context.isBlank()) null else db.model.infer(context)
        if (key.isEmpty()) {
            val options = ctx?.best { w ->
                profileWeight(w, profile) + .38f * ln((1 + (personal[w] ?: 0).coerceIn(0, 100)).toFloat())
            } ?: db.frequent.take(3)
            return options.map { caseLike(it, "") }
        }

        val top = Choices()
        top.add(prefix, 100f)
        fun add(w: String) {
            val count = db.frequency(w)
            if (w != key) {
                val score = ln(count.toFloat()) - .25f * (w.length - key.length) +
                    (ctx?.lift(w) ?: 0f) * .65f + profileWeight(w, profile)
                top.add(caseLike(w, prefix), score)
            }
        }
        db.matching(key, ::add)
        // A rare form may be suggested or protected against replacement, but
        // cannot by itself trigger an automatic substitution.
        db.forms?.matching(key) { w, freq ->
            val bonus = when {
                w.length == key.length && 'ё' in w -> 18f
                freq >= 500 && profile == "chat" -> 1.6f
                else -> 0f
            }
            top.add(caseLike(w, prefix), ln(freq.toFloat()) - .25f * (w.length - key.length) +
                .65f * (ctx?.lift(w) ?: 0f) + bonus)
        }
        if (ru && 'е' in key) {
            for (i in key.indices) if (key[i] == 'е')
                db.matching(key.replaceRange(i, i + 1, "ё"), ::add)
            db.withYo(key)?.let { top.add(caseLike(it, prefix), 19f) }
        }
        for ((name, weight) in personal) {
            val lower = canonical(name)
            if (lower.isEmpty() || lower.first() !in db.alphabet ||
                !normalizedE(lower).startsWith(normalizedE(key))) continue
            val score = if (weight < 2) 6.3f else 16f + ln(weight.toFloat())
            top.add(caseLike(name, prefix), score - .22f * (name.length - prefix.length))
        }
        corrections(key, db, ctx, profile, suggestForms = true) { w, value ->
            top.add(caseLike(w, prefix), 6.7f + value)
        }
        return top.list()
    }

    /** Called only inside the boundary strip. Never override a known continuation. */
    fun prefer(prefix: String, center: String, other: String, ru: Boolean): Boolean {
        if (prefix.length !in 2..20 || center.length != 1 || other.length != 1) return false
        val db = language(ru)
        val key = canonical(prefix)
        val a = center[0].lowercaseChar()
        val b = other[0].lowercaseChar()
        return db.neighbors(a, b) && !db.probable(key + a) && db.probable(key + b)
    }

    fun swipe(
        points: List<TracePoint>, map: Map<Char, Pair<Float, Float>>, context: String,
        ru: Boolean, personal: Map<String, Int>, profile: String
    ): List<String> {
        if (profile == "private" || profile == "code") return emptyList()
        val db = language(ru)
        val ctx = if (context.isBlank()) null else db.model.infer(context)
        return PredictTrace(db).decode(points, map, personal) { word ->
            (ctx?.lift(word) ?: 0f) + profileWeight(word, profile)
        }.map { caseLike(it, "") }
    }

    companion object {
        private val plain = Regex("(?:[а-яё]+(?:-[а-яё]+)?|[a-z]+(?:['-][a-z]+)?)")
        private val consonants = Regex("[^aeiouyаеёиоуыэюя]{7,}")
        private val repeated = Regex("(.)\\1{3,}")
        private val blockedContext = Regex("(?:https?://|[\\\\@/_#=]|[a-zа-яё0-9]\\.[a-zа-яё0-9]*$)", RegexOption.IGNORE_CASE)
        private val chat = setOf("привет", "спасибо", "давай", "пока", "круто", "завтра", "люблю",
            "hi", "thanks", "love", "cool", "hey", "tomorrow", "bye", "great")
        private val work = setOf("проект", "документ", "отчёт", "коллеги", "задача", "нужно", "сроки",
            "report", "file", "project", "meeting", "please", "send", "team", "work")

        private fun technical(context: String, word: String): Boolean {
            if (word.any { !it.isLetter() && it !in "-'’" }) return true
            if (context.lastOrNull()?.isWhitespace() != false) return false
            val tail = context.takeLast(120).takeLastWhile { !it.isWhitespace() }
            return tail.lastOrNull()?.isLetterOrDigit() == true || blockedContext.containsMatchIn(tail)
        }

        fun canLearn(word: String): Boolean {
            if (word.length !in 2..23 || !word.all { it.isLetter() || it in "-'’" }) return false
            val lower = canonical(word)
            if (!plain.matches(lower) || repeated.containsMatchIn(lower) ||
                consonants.containsMatchIn(lower) || word.drop(1).any(Char::isUpperCase)) return false
            if (lower.length >= 12 && lower.toSet().size * 5 > lower.length * 4) return false
            return true
        }

        internal fun profileWeight(word: String, profile: String): Float = when {
            profile == "chat" && word in chat -> 1.6f
            profile == "work" && word in work -> 1.8f
            else -> 0f
        }
    }
}

