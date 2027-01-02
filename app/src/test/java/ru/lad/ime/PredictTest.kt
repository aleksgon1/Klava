package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class PredictTest {
    companion object {
        private val root = if (File("src/main/assets/predict").isDirectory) File("..") else File(".")
        private fun asset(path: String) = File(root, "app/src/main/assets/$path")
        private val predictor by lazy { Predict { asset(it).inputStream() } }
        private val empty = emptyMap<String, Int>()
        private val ruRows = listOf("йцукенгшщзхъ", "фывапролджэ", "ёячсмитьбю")
        private val enRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

        private fun keys(ru: Boolean, split: Boolean = false): Map<Char, Pair<Float, Float>> {
            val rows = if (ru) ruRows else enRows
            return buildMap {
                rows.forEachIndexed { y, row ->
                    row.forEachIndexed { x, key ->
                        val gap = if (split && x >= row.length / 2) 2.5f else 0f
                        put(key, (x + .5f * (rows.first().length - row.length) + gap) to y * 1.3f)
                    }
                }
            }
        }

        private fun trace(word: String, map: Map<Char, Pair<Float, Float>>, rng: Random? = null) =
            word.lowercase().mapIndexed { i, letter ->
                val (x, y) = map.getValue(letter)
                fun noise() = if (rng == null) 0f else (rng.nextFloat() - .5f) * .4f
                TracePoint(x + noise(), y + noise(), 80L * i)
            }

        private fun sample(code: String, count: Int, seed: Int): List<String> {
            val map = keys(code == "ru")
            return asset("predict/$code.tsv").useLines { lines ->
                lines.map { it.substringBefore('\t') }
                    .filter { w -> w.length in 5..10 && w.all { it in map } }
                    .take(3000).toList().shuffled(Random(seed)).take(count)
            }
        }
    }

    @Test fun expandedFormsWorkForSwipingAndManualTyping() {
        for ((ru, examples) in listOf(
            true to listOf("свайпнули", "скриншотами", "репостнуть"),
            false to listOf("screenshotting", "ghosting", "wouldn't")
        )) for (word in examples) {
            assertTrue(word, predictor.known(word, ru))
            assertNull(word, predictor.correct(word, "", ru, empty, "normal"))
            for (split in listOf(false, true)) {
                val map = keys(ru, split)
                val path = trace(word.filter { it.isLetter() }, map)
                val options = predictor.swipe(path, map, "", ru, empty, "normal")
                assertTrue("$word, split=$split, $options", word in options)
            }
        }
        for ((wrong, target) in listOf("скринштоами" to "скриншотами", "screenshtoting" to "screenshotting")) {
            val ru = target.first() == 'с'
            fun suggest(key: String) = predictor.suggest(key, "", ru, empty, "normal")
            assertTrue("$wrong -> ${suggest(wrong)}", target in suggest(wrong))
            val prefix = target.dropLast(1)
            assertTrue("$prefix -> ${suggest(prefix)}", target in suggest(prefix))
            assertTrue(predictor.suggest(prefix, "", ru, empty, "private").isEmpty())
        }
    }

    @Test fun flowAcrossSpaceUsesBothPhysicalLayoutsAndKeepsTheWholePhrase() {
        for ((ru, values) in listOf(true to listOf("привет", "мир"), false to listOf("hello", "world"))) {
            for (layout in listOf("normal", "split")) {
                val config = KeysConfig(ru = ru, mode = layout)
                val zones = KeysLayout.zones(config, KeysLayout.rows(config, 0), 780f, 250f, 1f)
                val shape = KeysSwipeGeometry(zones)
                var time = 0L
                fun pt(zone: Zone) = TracePoint(zone.x / shape.unit, zone.y / shape.unit, (++time)*60)
                val path = values.joinToString(" ").map { ch ->
                    if (ch == ' ') pt(zones.last { it.key.value == ":space" })
                    else pt(zones.first { it.key.value == ch.toString() })
                }
                val parts = KeysFlow.split(path, zones, shape.unit).map { SwipePart(it, shape.centers(it)) }
                assertEquals(2, parts.size)
                val contexts = mutableListOf<String>()
                val results = predictor.swipeWords(parts, "", ru, empty, "normal") {
                    contexts.add(it.trim()); emptyMap()
                }
                assertEquals(listOf("", values.first()), contexts)
                assertTrue("$layout $results", values.joinToString(" ") in results)
                assertTrue(predictor.swipeWords(parts, "", ru, empty, "private") { fail(); emptyMap() }.isEmpty())
                assertEquals(1, KeysFlow.split(path.take(values.first().length), zones, shape.unit).size)
            }
        }
    }

    @Test fun laterWordsResolveAmbiguityButCannotOverrideAClearPath() {
        val model = PredictModel(asset("predict/ru.bin").inputStream())
        fun score(tail: String, gap: Float = .2f): List<List<String>> {
            val rows = listOf(listOf(SwipeScore("свет", gap), SwipeScore("счёт", 0f))) +
                tail.split(" ").map { listOf(SwipeScore(it, 0f)) }
            return PredictGesture.decode(rows.size, "", { rows[it] }) { left, _ ->
                val ctx = if (left.isEmpty()) null else model.infer(left)
                val f: (String) -> Float = { ctx?.relevance(it) ?: 0f }
                f
            }
        }
        assertEquals(listOf("счёт", "свет"), score("за ужин").first())
        assertEquals(listOf("свет", "в", "квартире"), score("в квартире").map { it.first() })
        assertEquals("свет", score("за ужин", 8f).first().first())
        assertTrue(PredictGesture.decode(2, "", {
            if (it == 0) listOf(SwipeScore("свет", 1f)) else emptyList()
        }) { _, _ -> { _ -> 0f } }.isEmpty())
    }

    @Test fun alternateLayoutRequiresRealWordsAndDoesNotReplaceClearNativeStrokes() {
        assertTrue("привет" in predictor.suggest("ghbdtn", "", false, empty, "normal"))
        assertTrue("GitHub" in predictor.suggest("ПшеРги", "", true, empty, "normal"))
        assertTrue(predictor.suggest("ghbdtn", "", false, empty, "private").isEmpty())
        for (split in listOf(false, true)) {
            val map = keys(true, split)
            val parts = listOf("открой", "пшерги", "завтра").map { SwipePart(trace(it, map), map) }
            val words = predictor.swipeChoices(parts, "", true, empty, "normal") { emptyMap() }
            assertEquals("split=$split $words", listOf("открой", "GitHub", "завтра"), words.map { it.first() })
            assertTrue(words.all { it.size in 1..3 })
        }
    }

    @Test fun grayContinuationUsesThePersonalPhraseFirst() {
        assertEquals("как дела", predictor.phrase("Привет ", true, empty, "chat", empty, "как"))
        assertEquals("как работа", predictor.phrase("Привет ", true, empty, "chat", mapOf("как работа" to 2), "как"))
        assertEquals("for your help", predictor.phrase("Thank you ", false, empty, "normal", empty, "for"))
        assertNull(predictor.phrase("привет ", true, empty, "private", empty, "как"))
        assertNull(predictor.phrase("name@example.org ", false, empty, "normal", empty, "was"))
    }

    @Test fun interpolatedStrokeCanApproachSpaceAlongTheLastLetter() {
        val config = KeysConfig()
        val zones = KeysLayout.zones(config, KeysLayout.rows(config, 0), 1080f, 688f, 2.75f)
        val shape = KeysSwipeGeometry(zones)
        val path = "привет мир".map { ch ->
            val z = zones.first { it.key.value == (if(ch==' ') ":space" else ch.toString()) }
            (z.x+.08f*z.width)/shape.unit to (z.y-.06f*z.height)/shape.unit
        }
        val points = mutableListOf(TracePoint(path[0].first,path[0].second,0))
        for ((a,b) in path.zipWithNext()) for (step in 1..8) {
            points.add(TracePoint(a.first + (b.first-a.first)*step/8f,
                a.second + (b.second-a.second)*step/8f, points.size*9L))
        }
        val parts = KeysFlow.split(points, zones, shape.unit).map { SwipePart(it, shape.centers(it)) }
        val options = predictor.swipeWords(parts,"",true,empty,"normal"){ emptyMap() }
        assertEquals("cuts=${parts.map { it.path.first() to it.path.last() }} options=$options",
            "привет мир", options.first())
    }

    @Test fun invalidOrMissingSupplementDoesNotPreventCoreInput() {
        for (code in listOf("ru", "en")) {
            val open = { _: String -> throw java.io.FileNotFoundException() }
            assertNull(FormIndex.load(code, open, null))
            assertNull(FormIndex.load(code, open) { java.nio.ByteBuffer.allocate(24) })
            val index = FormIndex.load(code, { asset(it).inputStream() }, null)!!
            assertTrue(index.count > if (code == "ru") 2_000_000 else 150_000)
            assertFalse(index.matching("a"))
            assertEquals(0, index.frequency("?"))
        }
    }

    @Test fun personalWordsAreOnlyVisibleInTheSuppliedSnapshot() {
        val personal = mapOf("Кодилия" to 3)
        val keys = keys(true)
        val path = trace("Кодилия", keys)
        fun swipe(words: Map<String, Int>) = predictor.swipe(path, keys, "", true, words, "normal")
        fun suggestions(words: Map<String, Int>) = predictor.suggest("Кодил", "", true, words, "normal")
        assertEquals("Кодилия", swipe(personal).first())
        assertTrue("Кодилия" in suggestions(personal))
        assertFalse("Кодилия" in swipe(empty))
        assertFalse("Кодилия" in suggestions(empty))
        assertTrue(predictor.swipe(path, keys, "", true, personal, "private").isEmpty())
        assertTrue(predictor.suggest("Код", "", true, personal, "private").isEmpty())
        assertNull(predictor.correct("првиет", "", true, mapOf("Првиет" to 2), "chat"))
    }

    @Test fun lettersAndPunctuationArePreserved() {
        fun fix(word: String, ctx: String = "", ru: Boolean = true) =
            predictor.correct(word, ctx, ru, empty, "normal")
        assertEquals("Привет", fix("Првиет"))
        assertEquals("world", fix("wrold", "", false))
        assertEquals("првиет", predictor.suggest("првиет", "", true, empty, "normal").first())
        assertTrue("привет" in predictor.suggest("првиет", "", true, empty, "normal"))
        assertTrue("ёлка" in predictor.suggest("елка", "", true, empty, "normal"))
        for (word in listOf("ё", "объект", "блядь", "Аndroid", "время")) assertNull(fix(word))
        for (word in listOf("OpenWrt", "don’t", "e-mail", "I'm", "shit", "fuck", "Android"))
            assertNull(fix(word, "", false))
        assertNull(fix("првиет", "test@"))
        assertNull(fix("wrold", "https://", false))
        assertTrue(Predict.canLearn("Кодилия"))
        assertTrue(Predict.canLearn("пиздец"))
        for (word in listOf("a@example.org", "https://example.org", "abc123", "asdfghjklmn", "555", "Кoд", "AaAaaAaaaa"))
            assertFalse(word, Predict.canLearn(word))
    }

    @Test fun emojiCategoriesAndSearch() {
        assertEquals(9, predictor.categories.size)
        assertTrue("🎂" in predictor.emojis("Еда"))
        assertTrue("🎂" in predictor.emojis("день рождения"))
        assertTrue("🎂" in predictor.emojis("happy birthday"))
        assertEquals("🎂", predictor.emojiHint("Поздравляю с днём рождения!"))
        assertEquals("🎂", predictor.emojiHint("Happy Birthday!"))
        assertNull(predictor.emojiHint("github"))
    }

    @Test fun modelComparisonOnWithheldSentences() {
        for (code in listOf("ru", "en")) {
            val model = PredictModel(asset("predict/$code.bin").inputStream())
            val cases = File(root, "tools/predict_test_$code.tsv").readLines()
            assertEquals(500, cases.size)
            val hits = IntArray(4)
            var changed = 0
            for (line in cases) {
                val (prefix, target) = line.split('\t')
                val ranks = PredictModel.Variant.entries.map { model.infer(prefix, it).best() }
                for ((i, rank) in ranks.withIndex()) if (target in rank) hits[i]++
                if (ranks[1] != ranks[3]) changed++
                val actual = predictor.suggest("", "$prefix ", code == "ru", empty, "normal")
                assertEquals(ranks[3].map { it.lowercase() }, actual.map { it.lowercase() })
            }
            println("$code top-3 /500 frequency, bigram, INT8, combined " + hits.toList() + " changed=$changed")
            assertTrue(changed > 0)
            assertTrue(hits[3] >= hits[0] + 15)
        }
    }

    @Test fun deterministicTyposAndKnownWords() {
        for (code in listOf("ru", "en")) {
            val ru = code == "ru"
            val words = sample(code, 500, 870)
            val rows = if (ru) ruRows else enRows
            val wrong = words.count { predictor.correct(it, "", ru, empty, "normal") != null }
            var right = 0
            var harmful = 0
            for ((i, word) in words.take(200).withIndex()) {
                val k = (1 until word.lastIndex).firstOrNull { word[it] != word[it + 1] } ?: 1
                val row = rows.first { word[k] in it }
                val col = row.indexOf(word[k])
                val typo = when (i % 4) {
                    0 -> word.replaceRange(k..k + 1, word[k + 1].toString() + word[k])
                    1 -> word.removeRange(k..k)
                    2 -> word.replaceRange(k..k, word[k].toString().repeat(2))
                    else -> word.replaceRange(k..k, row[if (col == 0) 1 else col - 1].toString())
                }
                val result = predictor.correct(typo, "", ru, empty, "normal")
                if (result?.lowercase() == word) right++ else if (result != null) harmful++
            }
            println("$code known false changes $wrong/500 typo recovered $right/200 wrong $harmful/200")
            assertEquals(0, wrong)
            assertTrue(right >= 160)
        }
    }

    @Test fun syntheticTracesOnBothLayouts() {
        for (code in listOf("ru", "en")) for (split in listOf(false, true)) {
            val ru = code == "ru"
            val map = keys(ru, split)
            val words = sample(code, 200, 993)
            var first = 0
            var three = 0
            repeat(3) { session ->
                val rng = Random(319 + session)
                for (word in words) {
                    val results = predictor.swipe(trace(word, map, rng), map, "", ru, empty, "normal")
                        .map { it.lowercase() }
                    if (results.firstOrNull() == word) first++
                    if (word in results) three++
                }
            }
            println("$code synthetic split=$split top1 $first/600 top3 $three/600")
            assertTrue(first >= 510)
            assertTrue(three >= 570)
        }
    }

    @Test fun everydayContinuationsAlsoWorkAfterANewSentenceOrDeferredSpace() {
        for ((context, expected) in listOf("Привет" to "как", "Hello" to "how",
            "Как у тебя" to "дела", "Всё хорошо! Доброе" to "утро",
            "С днем" to "рождения", "Спокойной" to "ночи", "See you. Good" to "morning",
            "How are" to "you")) {
            val russian = expected.first() in 'а'..'я'
            for (end in listOf("", " ")) {
                val choices = predictor.suggest("", context+end, russian, empty, "normal")
                assertEquals(expected, choices.first().lowercase())
                assertEquals(3, choices.distinct().size)
            }
        }
    }

    @Test fun shippedSwipeWeightsLoadAndChangeThePureGeometryRanking() {
        val net = asset("predict/swipe.bin").inputStream().use { SwipeNet(it) }
        assertTrue(net.score(FloatArray(SwipeNet.FEATURES)).isFinite())
        assertTrue(runCatching { SwipeNet(byteArrayOf(1,2,3).inputStream()) }.isFailure)
        val fallback = PredictLexicon({ asset(it).inputStream() }, "ru", ruRows)
        val map = keys(true)
        val rng = Random(134)
        val differences = sample("ru", 80, 761).count { word ->
            val path = trace(word, map, rng)
            val geometric = PredictTrace(fallback).decode(path, map, empty) { 0f }
            val actual = predictor.swipe(path, map, "", true, empty, "normal")
            geometric != actual.map { it.lowercase() }
        }
        assertTrue("Neural ranking was not applied", differences > 0)
    }

    @Test fun neuralSignalReachesSwipeRanking() {
        for (code in listOf("ru", "en")) {
            val ru = code == "ru"
            val db = PredictLexicon({ asset(it).inputStream() }, code, if (ru) ruRows else enRows)
            val map = keys(ru)
            val rng = Random(811)
            val cases = File(root, "tools/predict_test_$code.tsv").readLines()
            var total = 0
            var changes = 0
            for (line in cases) {
                val (prefix, word) = line.split('\t')
                if (word.length !in 2..12 || !word.all { it in map } || !db.known(word)) continue
                val path = trace(word, map, rng)
                val before = db.model.infer(prefix, PredictModel.Variant.BIGRAM)
                val after = db.model.infer(prefix, PredictModel.Variant.COMBINED)
                val baseline = PredictTrace(db).decode(path, map, empty, before::lift)
                val combined = PredictTrace(db).decode(path, map, empty, after::lift)
                if (baseline != combined) changes++
                total++
            }
            println("$code neural component changed swipe ranking $changes/$total")
            assertTrue(changes > 0)
        }
    }
}

