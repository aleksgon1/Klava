package ru.lad.ime

import java.io.DataInputStream
import java.io.IOException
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
    class Entry(val word: String, val count: Int) {
        var popularity = ln(1f + count)
    }
    private val counts = HashMap<String, Entry>(if (code == "ru") 108000 else 76000)
    val typos: TypoSearch
    private val sorted: Array<String>
    // Reuse the same entries after loading usage data. Swipe scoring can read
    // their final popularity directly, without hashing every candidate again.
    private val byEnd = HashMap<Int, MutableList<Entry>>()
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
                val entry = Entry(key, line.substring(tab + 1).toInt())
                if (counts.putIfAbsent(key, entry) != null) continue
                if (first.size < 4) first.add(key)
                if ('ё' in key) alternatives.putIfAbsent(normalizedE(key), key)
                if (key.length in 2..24 && key.all { it in alphabet }) {
                    val edge = edge(key.first(), key.last())
                    byEnd.getOrPut(edge) { ArrayList() }.add(entry)
                }
            }
        }
        load("$code.tsv")
        load("$code.extra.tsv")
        frequent = first
        sorted = counts.keys.sorted().toTypedArray()
        // Optional cross-domain frequencies. Reject stale ordering as a whole
        // so a rebuilt TSV can never assign a word its neighbour's weight.
        try {
            DataInputStream(open("predict/$code.usage").buffered()).use { stream ->
                if (stream.readInt() != 0x55534731 || stream.readInt() != sorted.contentHashCode()) return@use
                val usage = ByteArray(sorted.size).also(stream::readFully)
                if (stream.read() != -1) return@use
                val offset = if (code == "ru") 1.65f else .65f
                for (i in sorted.indices) {
                    val entry = counts.getValue(sorted[i])
                    val z = (usage[i].toInt() and 255) / 25f
                    val prior = (z * 2.302585f - offset).coerceIn(2f, 15f)
                    entry.popularity = if (z > 0) .58f * entry.popularity + .42f * prior
                        else (entry.popularity - 1.3f).coerceAtLeast(0f)
                }
            }
        } catch (_: IOException) {
            // Core frequency from the TSV is available offline on its own.
        }
        rows.forEachIndexed { row, line ->
            val text = line.removePrefix("ё")
            text.forEachIndexed { column, ch ->
                x[ch.code] = column * 2 + (rows[0].length - text.length)
                y[ch.code] = row
            }
        }
        // Ё is to the left of 1, not on the same row as Я.
        if ('ё' in alphabet) { x['ё'.code] = 0; y['ё'.code] = -1 }
        typos = TypoSearch(this, sorted)
    }

    private fun edge(a: Char, b: Char) = (a.code shl 16) or b.code
    fun trajectories(a: Char, b: Char): List<Entry> = byEnd[edge(a, b)].orEmpty()
    fun frequency(key: String): Int = counts[key]?.count ?: 0
    fun popularity(key: String): Float = counts[key]?.popularity ?: 0f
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

    /** One slip in the typed part, followed by an untyped suffix. Each
     * variant scans only a contiguous range of the core dictionary. */
    fun nearby(prefix: String, consume: (String) -> Unit) {
        if (prefix.length !in 3..16 || prefix.any { it !in alphabet }) return
        val chars = prefix.toCharArray()
        for (i in chars.indices) {
            val original = prefix[i]
            for (c in alphabet) if (original != c && neighbors(original, c)) {
                chars[i] = c
                matching(chars.concatToString(), consume)
            }
            if (i > 0 && original != prefix[i - 1]) {
                chars[i] = prefix[i - 1]
                chars[i - 1] = original
                matching(chars.concatToString(), consume)
                chars[i - 1] = prefix[i - 1]
            }
            chars[i] = original
        }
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
        fun isEmpty() = words.isEmpty()
        fun bestWithMargin(gap: Float): String? =
            words.firstOrNull()?.takeIf { values.size < 2 || values[0] - values[1] >= gap }
    }

    private fun corrections(
        key: String, db: PredictLexicon, ctx: PredictModel.Context?, profile: String,
        suggestForms: Boolean = false,
        include: (String, Float, Float) -> Unit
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
            val prior = db.popularity(w).takeIf { it > 0f } ?: ln(1f + count)
            val score = .35f * prior + bonus + .4f * (ctx?.relevance(w) ?: 0f) +
                .4f * profileWeight(w, profile)
            include(w, score, bonus)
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
    ): String? = spelling(word, context, ru, personal, profile, forPrediction = false)

    private fun spelling(
        word: String, context: String, ru: Boolean, personal: Map<String, Int>, profile: String,
        forPrediction: Boolean
    ): String? {
        if (profile == "code" || profile == "private" || word.length !in 4..24 ||
            word.drop(1).any { it.isUpperCase() } && !word.all { it.isUpperCase() } ||
            word.all { it.isUpperCase() } && word.length < 6 ||
            technical(context, word)) return null
        val key = canonical(word)
        val db = language(ru)
        if (key.any { it !in db.alphabet } || db.known(key) ||
            personal.any { canonical(it.key) == key && it.value >= 2 }) return null
        if (word[0].isUpperCase() && context.isNotBlank() &&
            context.trimEnd().lastOrNull() !in listOf('.', '!', '?', '\n')) return null
        val ctx = if (context.isBlank()) null else db.model.infer(context)
        val choices = Choices()
        val floor = if (ru) 350 else 850
        var highest = Float.NEGATIVE_INFINITY
        var closest = 0f
        corrections(key, db, ctx, profile) { w, score, bonus ->
            if (db.frequency(w) >= floor) {
                choices.add(w, score)
                if (score > highest) {
                    highest = score
                    closest = bonus
                }
            }
        }
        // Inference can use a likely neighbour even when the two best
        // alternatives are too close to safely replace the typed word.
        val gap = if (forPrediction) .45f else if (ru) .85f else 1.05f
        val single = choices.bestWithMargin(gap)
        // Earlier words may be names or unfamiliar inflections. Only use a
        // neighbouring key or a transposition, never infer missing syllables.
        if (forPrediction) return single?.takeIf { closest >= 1.2f && it.length == key.length }
        if (single == null && !choices.isEmpty()) return null
        if (single != null) {
            // An unfamiliar name or slang word can look like an ordinary
            // noun with its initial removed. Keep such repairs optional.
            if (word[0].isUpperCase() && closest < 2f) {
                if (closest < 0f || single.first() != key.first()) return null
                if (key.length <= 6 && key.length == single.length &&
                    db.frequency(single) < floor * 40 && (ctx?.relevance(single) ?: 0f) < 2f) return null
            }
            if (key.length <= 6 && single == key.drop(1) && key[0] != key[1] &&
                (ctx?.relevance(single) ?: 0f) < 2f) return null
        }
        if (single != null && (closest >= 1.2f || db.frequency(single) >= floor * 4))
            return caseLike(single, word)

        // A low-frequency word one distant key away is sometimes a worse
        // explanation than two neighbouring keys in a common word.
        val multi = db.typos.best(key, ctx, profile, capitalized = word[0].isUpperCase())
        val best = when {
            single == null -> multi
            multi == null -> single
            db.popularity(multi) - db.popularity(single) >= 2.4f &&
                (ctx == null || ctx.relevance(multi) >= ctx.relevance(single)) -> multi
            else -> single
        }
        return best?.let { caseLike(it, word) }
    }

    // A misspelt previous word can hide an otherwise strong continuation.
    // Use a confident spelling only for inference, never edit earlier text.
    private fun predictionContext(
        context: String, ru: Boolean, personal: Map<String, Int>, profile: String
    ): PredictModel.Context? {
        if (context.isBlank()) return null
        val db = language(ru)
        val window = context.takeLast(320).trimEnd(' ', '\t')
        val last = window.takeLastWhile { it.isLetter() }
        if (last.length in 4..24 && !db.known(canonical(last))) {
            val before = window.dropLast(last.length)
            val repair = spelling(last, before, ru, personal, profile, forPrediction = true)
            if (repair != null) return db.model.infer(before + repair)
        }
        return db.model.infer(context)
    }

    fun suggest(
        prefix: String, context: String, ru: Boolean, personal: Map<String, Int>, profile: String
    ): List<String> {
        if (profile == "private" || profile == "code") return emptyList()
        val db = language(ru)
        val key = canonical(prefix)
        if (prefix.length > 30 || key.any { it !in db.alphabet && it !in "'-" } ||
            key.isNotEmpty() && technical(context, prefix)) return emptyList()
        val ctx = predictionContext(context, ru, personal, profile)
        if (key.isEmpty()) {
            val options = ctx?.best { w ->
                profileWeight(w, profile) + .38f * ln((1 + (personal[w] ?: 0).coerceIn(0, 100)).toFloat())
            } ?: db.frequent.take(3)
            return options.map { caseLike(it, "") }
        }

        val top = Choices()
        top.add(prefix, 100f)
        // Offer a verified spelling without auto-replacing a possible name.
        if (key.length >= 3 && !db.known(key) && personal.keys.none { it.equals(prefix, true) }) {
            val other = LayoutSwitch.alternate(prefix)
            val spelling = LayoutSwitch.brands[canonical(other)]
            if (spelling != null || language(!ru).known(canonical(other)))
                top.add(spelling ?: other, 40f)
        }
        fun complete(w: String, penalty: Float) {
            if (w.length <= key.length) return
            val score = .83f * db.popularity(w) - .30f * (w.length - key.length) +
                1.15f * (ctx?.relevance(w) ?: 0f) + profileWeight(w, profile) - penalty
            top.add(caseLike(w, prefix), score)
        }
        fun add(w: String) = complete(w, 0f)
        db.matching(key, ::add)
        // Before the third keystroke consider only strong predictions, not
        // every dictionary word starting within one key of a short prefix.
        if (key.length == 2 && ctx != null) for (candidate in ctx.best()) {
            if (candidate.length <= 2 || ctx.relevance(candidate) < 2f) continue
            val i = if (candidate[0] == key[0]) 1 else 0
            if (candidate[1 - i] == key[1 - i] && db.neighbors(key[i], candidate[i]))
                complete(candidate, 2.35f)
        }
        db.nearby(key) { w -> complete(w, 2.35f) }
        // A rare form may be suggested or protected against replacement, but
        // cannot by itself trigger an automatic substitution.
        db.forms?.matching(key) { w, freq ->
            val bonus = when {
                w.length == key.length && 'ё' in w -> 18f
                freq >= 500 && profile == "chat" -> 1.6f
                else -> 0f
            }
            top.add(caseLike(w, prefix), .83f * ln(1f + freq) - .30f * (w.length - key.length) +
                1.15f * (ctx?.relevance(w) ?: 0f) + bonus)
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
            val score = if (weight < 2) 4.5f else 18f + ln(weight.toFloat())
            top.add(caseLike(name, prefix), score - .22f * (name.length - prefix.length))
        }
        corrections(key, db, ctx, profile, suggestForms = true) { w, value, _ ->
            val prior = db.popularity(w)
            val score = 1.25f + value + .29f * prior + .72f * (ctx?.relevance(w) ?: 0f)
            top.add(caseLike(w, prefix), score)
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
    ) = swipeWords(listOf(SwipePart(points, map)), context, ru, personal, profile) { emptyMap() }

    /** Compatibility surface for callers that only need full phrase guesses. */
    internal fun swipeWords(
        sections: List<SwipePart>, context: String, ru: Boolean, personal: Map<String, Int>,
        profile: String, learned: (String) -> Map<String, Int>
    ): List<String> {
        val words = swipeChoices(sections, context, ru, personal, profile, learned)
        if (words.isEmpty()) return emptyList()
        if (words.size == 1) return words.single()
        val best = words.map { it.first() }
        return buildList {
            add(best.joinToString(" "))
            for (rank in 1..2) for (i in words.indices.reversed()) {
                val option = words[i].getOrNull(rank) ?: continue
                add(best.toMutableList().apply { set(i, option) }.joinToString(" "))
                if (size == 3) return@buildList
            }
        }
    }

    internal fun swipeChoices(
        sections: List<SwipePart>, context: String, ru: Boolean, personal: Map<String, Int>,
        profile: String, learned: (String) -> Map<String, Int>
    ): List<List<String>> {
        if (sections.isEmpty() || sections.size > 32 || profile in listOf("private", "code")) return emptyList()
        val db = language(ru)
        val names = PredictGesture.spellings + personal
        fun stroke(i: Int): List<SwipeScore> {
            val (points, map) = sections[i]
            val shortest = points.firstOrNull() ?: return emptyList()
            val one = sections.size > 1 && points.all {
                kotlin.math.hypot(it.x - shortest.x, it.y - shortest.y) < .45f
            }
            if (one) {
                val nearest = map.minByOrNull { (_, pos) ->
                    kotlin.math.hypot(pos.first - shortest.x, pos.second - shortest.y)
                }?.key ?: return emptyList()
                if (nearest !in (if (ru) "аяивокусэбжз" else "ai")) return emptyList()
                return listOf(SwipeScore(caseLike(nearest.toString(), ""), 0f))
            }
            val primary = PredictTrace(db).ranked(points, map, if (ru) personal else names, 10) {
                profileWeight(it, profile)
            }.map { it.copy(word = caseLike(it.word, "")) }
            // A clear native gesture always wins. Try the other alphabet only
            // on uncertain paths and insist on a much closer physical match.
            val deviation = primary.firstOrNull()?.deviation ?: Float.POSITIVE_INFINITY
            if (deviation < .28f) return primary
            val alternate = PredictTrace(language(!ru)).ranked(points, PredictGesture.opposite(map),
                if (ru) names else personal, 4) { 0f }.firstOrNull {
                it.word.length >= 4 && it.deviation < .25f && it.deviation + .20f < deviation
            } ?: return primary
            return primary + alternate.copy(score = alternate.score - 1.5f)
        }
        return PredictGesture.decode(sections.size, context, ::stroke) { left, first ->
            val recent = if (first) learned(left) else emptyMap()
            val boost = mutableMapOf<String, Float>()
            for ((completion, count) in recent) {
                val key = completion.substringBefore(' ')
                boost[key] = maxOf(boost[key] ?: 0f, (1f + ln(1f + count)).coerceAtMost(5f))
            }
            val ctx = when {
                left.isBlank() -> null
                left == context -> predictionContext(left, ru, personal, profile)
                else -> db.model.infer(left)
            }
            val score: (String) -> Float = { word -> (ctx?.relevance(word) ?: 0f) + (boost[word] ?: 0f) }
            score
        }
    }

    internal fun phrase(
        context: String, ru: Boolean, personal: Map<String, Int>, profile: String,
        learned: Map<String, Int>, first: String?
    ): String? {
        val left = context.trimEnd(' ', '\t')
        if (profile in listOf("private", "code") || left.lastOrNull()?.isLetter() != true ||
            Words.guarded(left)) return null
        learned.filterKeys { ' ' in it }.maxByOrNull { it.value }?.let { return it.key }
        val lower = left.lowercase()
        val starters = if (ru) russianPhrases else englishPhrases
        for ((prefix, tail) in starters)
            if (lower == prefix || lower.endsWith(" $prefix")) return tail
        val one = first ?: return null
        if (left.endsWith(one, ignoreCase = true) || one.any { !it.isLetter() }) return null
        val next = predictionContext("$left $one", ru, personal, profile) ?: return null
        val two = next.best().firstOrNull() ?: return null
        if (one.equals(two, true) || two.length < 2 || next.relevance(two) < 3f) return null
        return one + " " + caseLike(two, "")
    }

    companion object {
        private val russianPhrases = mapOf(
            "привет" to "как дела", "доброе утро" to "как дела",
            "добрый день" to "подскажите пожалуйста", "спасибо" to "за помощь",
            "я буду" to "через час", "можешь" to "мне помочь",
            "дай знать" to "когда будешь", "я уже" to "в пути"
        )
        private val englishPhrases = mapOf(
            "hi" to "how are you", "hello" to "how are you", "thank you" to "for your help",
            "thanks" to "for your help", "let me" to "know when", "can you" to "help me",
            "i am" to "on my way", "i will" to "be there"
        )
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

