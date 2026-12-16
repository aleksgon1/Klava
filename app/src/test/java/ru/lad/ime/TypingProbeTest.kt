package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** Compare releases without using the release dictionary to select examples. */
class TypingProbeTest {
    private val root = if (File("src/main/assets/predict").isDirectory) File("..") else File(".")
    private val predict = Predict { File(root, "app/src/main/assets/$it").inputStream() }
    private val personal = emptyMap<String, Int>()
    private data class Case(val before: String, val word: String)

    private fun cases(code: String) = File(root, "tools/predict_test_$code.tsv").readLines().map {
        val (context, word) = it.split('\t')
        Case("$context ", word)
    }.also { assertEquals(500, it.size) }

    private class Hits {
        var first = 0
        var three = 0
        fun record(word: String, results: List<String>) {
            val choices = results.map { it.lowercase() }
            assertTrue(choices.size <= 3 && choices.distinct().size == choices.size)
            if (word == choices.firstOrNull()) first++
            if (word in choices) three++
        }
        override fun toString() = "$first/$three"
    }

    @Test fun nextWord() {
        for (code in listOf("ru", "en")) {
            val hits = Hits()
            val prompts = cases(code)
            for ((before, word) in prompts) {
                hits.record(word, predict.suggest("", before, code == "ru", personal, "normal"))
            }
            println("next $code n=500 top1/top3=$hits prompts=" + prompts.hashCode())
            assertTrue(hits.three >= if (code == "ru") 95 else 118)
        }
    }

    private fun prompts(code: String): List<Case> {
        val everyday = if (code == "ru") listOf(
            "большое спасибо", "хорошо давай", "ты уже дома", "могу завтра", "всё хорошо", "где ты",
            "приду чуть позже", "да конечно", "всем привет", "я уже еду", "а ты когда", "вот сейчас",
            "покажи пожалуйста", "перезвоню вечером", "я тебя люблю", "очень приятно", "всё равно",
            "скоро буду", "да это понятно", "я не могу", "я не знаю", "это очень круто", "пока нет",
            "ты где", "до встречи", "доброе утро", "спокойной ночи", "скинь адрес", "я на работе",
            "что случилось", "мне тоже", "всё отлично"
        ) else listOf(
            "no thanks", "see you tomorrow", "are you home", "have a good day", "how are you", "call me",
            "on my way", "yes please", "running late", "be right there", "a few minutes", "take care",
            "talk to you later", "what happened", "i love this", "very nice", "thanks again", "see you soon",
            "sounds great", "i will try", "i think so", "that looks good", "of course", "right now",
            "i am ready", "good morning", "good night", "send the address", "i am working", "let me know",
            "me too", "that is perfect"
        )
        val chat = everyday.map { Case(it.substringBeforeLast(' ') + " ", it.substringAfterLast(' ')) }
        val letters = if (code == "ru") Regex("[а-яё]{2,12}") else Regex("[a-z]{2,12}")
        return (chat + cases(code)).filter { letters.matches(it.word) && it.word.toSet().size > 1 }
            .distinctBy { it.word }.take(224).also { chosen ->
                assertEquals(224, chosen.size)
                // Report coverage only after the sample is fixed, retaining out-of-vocabulary items.
                val targets = chosen.map { it.word }.toSet()
                val known = mutableSetOf<String>()
                for (name in listOf("$code.tsv", "$code.extra.tsv")) {
                    val file = File(root, "app/src/main/assets/predict/$name")
                    if (file.isFile) file.forEachLine {
                        val word = it.substringBefore('\t')
                        if (word in targets) known.add(word)
                    }
                }
                println("coverage $code known=" + known.size + "/224")
            }
    }

    private data class Point(val x: Float, val y: Float) {
        fun distance(p: Point) = sqrt((x - p.x) * (x - p.x) + (y - p.y) * (y - p.y))
        fun to(p: Point, f: Float) = Point(x + f * (p.x - x), y + f * (p.y - y))
    }

    private class Board(ru: Boolean, mode: String) {
        private val config = KeysConfig(ru = ru, mode = mode)
        private val rows = KeysLayout.rows(config, 0)
        private val width = if (mode == "split") 768f else 392f
        private val zones = KeysLayout.zones(config, rows, width, rows.size * config.rowDp.toFloat(), 1f)
        private val letters = zones.filter { it.key.letter }
        private val copies = letters.groupBy { it.key.value.single().lowercaseChar() }
        val geometry = KeysSwipeGeometry(zones)

        private fun route(word: String, random: Random): List<Zone> {
            val chosen = mutableMapOf<Char, Zone>()
            var x = if (random.nextBoolean()) 0f else width
            return word.map { c ->
                chosen.getOrPut(c) { copies.getValue(c).minBy { abs(it.x - x) } }.also { x = it.x }
            }
        }

        fun stroke(word: String, seed: Long, stress: Boolean, hz: Int): List<TracePoint> {
            val random = Random(seed * 1_000_003L)
            val edges = Random(seed * 3_000_017L)
            fun noise() = random.nextGaussian().toFloat().coerceIn(-2f, 2f)
            val dx = noise() * .12f
            val dy = noise() * .11f
            val keys = route(word, random)
            val path = keys.mapIndexed { i, key ->
                val slip = stress && (i == 0 && seed % 3 != 1L || i == keys.lastIndex && seed % 3 != 0L)
                val x = key.x + (dx + noise() * .19f) * key.width
                val y = key.y + (dy + noise() * .16f) * key.height
                val adjacent = if (!slip) null else letters.filter {
                    it.top == key.top && it != key && abs(it.x - key.x) < key.width * 1.4f
                }.let { if (it.isEmpty()) null else it[edges.nextInt(it.size)] }
                val shifted = if (adjacent == null) x else
                    key.x + (adjacent.x - key.x) * (.54f + edges.nextFloat() * .34f)
                Point(shifted.coerceIn(.5f, width - .5f), y)
            }
            // Round each turn with a quadratic Bezier. Segment times vary with distance.
            val unit = geometry.unit
            val points = ArrayList<TracePoint>()
            val pace = .78f + random.nextFloat() * .52f
            var elapsed = 0f
            var frame = 0
            fun line(a: Point, b: Point, c: Point = a.to(b, .5f)) {
                val end = elapsed + pace * (12f + 18f * sqrt((a.distance(c) + c.distance(b)) / unit))
                while (frame * 1000f / hz < end) {
                    val time = frame++ * 1000f / hz
                    val t = (time - elapsed) / (end - elapsed)
                    val q = a.to(c, t).to(c.to(b, t), t)
                    points += TracePoint(q.x / unit + noise() * .018f, q.y / unit + noise() * .018f,
                        Math.round(time).toLong())
                }
                elapsed = end
            }
            var from = path.first()
            for (i in 1 until path.lastIndex) {
                val p = path[i]
                val radius = unit * (.55f + random.nextFloat() * .85f)
                fun trim(other: Point) = p.to(other, min(.46f, radius / p.distance(other).coerceAtLeast(.01f)))
                val out = trim(path[i + 1])
                line(from, trim(path[i - 1]))
                line(trim(path[i - 1]), out, p)
                from = out
            }
            line(from, path.last())
            points += TracePoint(path.last().x / unit, path.last().y / unit, Math.round(elapsed).toLong())
            return points
        }

        // Count an unclaimed stroke as a miss, including DOWN outside a letter.
        fun claimed(points: List<TracePoint>): Boolean {
            val u = geometry.unit
            val x = points.first().x * u
            val y = points.first().y * u
            val start = letters.firstOrNull { it.contains(x, y) } ?: return false
            val motion = KeysMotion(config, start, x, y, 1f, 8f)
            for (p in points.drop(1)) motion.move(p.x * u, p.y * u)
            return motion.phase == KeysMotion.Phase.SWIPE
        }
    }

    @Test fun roundedStrokes() {
        for (code in listOf("ru", "en")) {
            val prompts = prompts(code)
            for (mode in listOf("normal", "split")) evaluate(code, mode, prompts)
        }
    }

    private fun evaluate(code: String, mode: String, prompts: List<Case>) {
        val ru = code == "ru"
        val board = Board(ru, mode)
        for (stress in listOf(false, true)) {
            val plain = Hits()
            val contextual = Hits()
            var skipped = 0
            var fingerprint = prompts.hashCode()
            for ((i, case) in prompts.withIndex()) {
                val points = board.stroke(case.word, 37201L + i, stress, intArrayOf(60, 90, 120)[i / 3 % 3])
                fingerprint = 31 * fingerprint + points.hashCode()
                if (!board.claimed(points)) {
                    skipped++
                    continue
                }
                val map = board.geometry.centers(points)
                fun run(before: String) = predict.swipe(points, map, before, ru, personal, "normal")
                plain.record(case.word, run(""))
                contextual.record(case.word, run(case.before))
            }
            println("swipe $code $mode stress=$stress n=224 unclaimed=$skipped " +
                "top1/top3 plain=$plain context=$contextual samples=$fingerprint")
            assertTrue(skipped < prompts.size / 10)
            for (hits in listOf(plain, contextual)) {
                assertTrue(hits.first >= if (stress) 40 else 130)
                assertTrue(hits.three >= if (stress) 90 else 165)
            }
        }
    }
}
