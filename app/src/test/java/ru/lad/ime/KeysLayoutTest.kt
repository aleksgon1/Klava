package ru.lad.ime

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class KeysLayoutTest {
    private fun layout(c: KeysConfig = KeysConfig(), page: Int = 0, w: Float = 360f): List<Zone> {
        val rows = KeysLayout.rows(c, page)
        return KeysLayout.zones(c, rows, w, rows.size * 50f, 1f)
    }
    private fun letters(c: KeysConfig) = layout(c).filter { it.key.letter }.joinToString("") { it.key.value }
    private fun face(value: String, c: KeysConfig = KeysConfig(), page: Int = 0) =
        layout(c, page).first { it.key.value == value }.key

    @Test fun russianAndEnglishRowsIncludeAllLetters() {
        assertEquals("ёйцукенгшщзхъфывапролджэячсмитьбю", letters(KeysConfig()))
        assertEquals("qwertyuiopasdfghjklzxcvbnm", letters(KeysConfig(ru = false)))
        assertEquals("QWERTYUIOPASDFGHJKLZXCVBNM", letters(KeysConfig(ru = false, shift = true)))
        assertEquals("ЁЙЦУКЕНГШЩЗХЪФЫВАПРОЛДЖЭЯЧСМИТЬБЮ", letters(KeysConfig(caps = true)))
        assertEquals("'", face("'", KeysConfig(ru = false)).title)
        assertEquals("ё", face("е", KeysConfig(compact = true)).options.first())
        assertEquals("Ъ", face("Ь", KeysConfig(compact = true, shift = true)).options.first())
    }

    @Test fun numberRowHasLeadingYoOrGraveButNumericAndSymbolPagesStayUnchanged() {
        for (c in listOf(KeysConfig(), KeysConfig(caps = true), KeysConfig(shift = true))) {
            val ru = KeysLayout.rows(c, 0)
            val en = KeysLayout.rows(c.copy(ru = false), 0)
            val yo = if (c.upper) "Ё" else "ё"
            assertEquals(yo + "1234567890", ru.first().joinToString("") { it.value })
            assertEquals("`1234567890", en.first().joinToString("") { it.value })
            assertEquals(listOf("~"), en.first().first().options)
            assertEquals(listOf(":shift", if (c.upper) "Я" else "я"), ru[3].take(2).map { it.value })
            assertEquals(yo, ru[1].first { it.value.lowercase() == "е" }.options.first())
            for (page in 1..2) {
                assertEquals("1234567890", KeysLayout.rows(c, page).first().joinToString("") { it.value })
                assertEquals("1234567890", KeysLayout.rows(c.copy(ru = false), page).first().joinToString("") { it.value })
            }
        }
        val secret = KeysConfig(ru = false, secure = true)
        assertTrue(face("`", secret).options.isEmpty())
        val compact = KeysConfig(compact = true)
        assertFalse(layout(compact).any { it.key.value == "ё" || it.key.value == "ъ" })
        assertEquals("ё", face("е", compact).options.first())
    }

    @Test fun hiddenNumberRowDoesNotRemoveHoldDigits() {
        val c = KeysConfig(digits = false, hints = false)
        assertEquals(4, KeysLayout.rows(c, 0).size)
        assertTrue(layout(c).none { it.key.digit })
        assertEquals(listOf("ё", "й"), layout(c).take(2).map { it.key.value })
        assertEquals(listOf("`", "q"), layout(c.copy(ru = false)).take(2).map { it.key.value })
        for ((i, ch) in "йцукенгшщз".withIndex()) {
            assertTrue(face(ch.toString(), c).options.contains("1234567890"[i].toString()))
        }
        assertEquals("0", face("p", c.copy(ru = false)).options.first())
    }

    @Test fun symbolsAndDirectCodeKeys() {
        val pages = layout(page = 1) + layout(page = 2)
        val symbolSet = pages.map { it.key.value }.toSet()
        for (ch in "№₽$€£¥«»()[]{}@#%/\\':_~`+×÷—…") assertTrue(ch.toString() in symbolSet)
        assertTrue(pages.count { it.key.value == ":abc" } == 2)
        assertTrue(pages.count { it.key.value == ":more" } == 2)
        assertTrue(face("#", page = 1).options.contains("№"))
        assertTrue(face("@", page = 1).options.containsAll(listOf("~", "`")))
        assertTrue(face("₽", page = 1).options.containsAll(listOf("$", "€")))
        val code = layout(KeysConfig(kind = "code")).map { it.key.value }
        for (ch in "()[]{}'\"_") assertTrue(ch.toString() in code)
        for (kind in listOf("email", "url")) {
            val row = KeysLayout.rows(KeysConfig(kind = kind), 0).last().map { it.value }
            assertTrue(row.containsAll(listOf("@", ".", "/")))
        }
    }

    @Test fun splitSharesSixLettersAndSpaceButNeverDigitsOrSymbols() {
        for (ru in listOf(true, false)) for (page in 0..2) {
            val c = KeysConfig(ru = ru, mode = "split", gapDp = 84)
            val split = layout(c, page, 708f)
            val shared = if (page != 0) "" else if (ru) "нгроит" else "tyghvb"
            val normal = layout(c.copy(mode = "normal"), page).map { it.key.value }
            assertEquals((normal + ":space" + shared.map { it.toString() }).sorted(),
                split.map { it.key.value }.sorted())
            assertTrue(split.all { it.right <= 312.001f || it.left >= 395.999f })
            assertEquals(listOf(false, true), split.filter { it.key.value == ":space" }.map { it.hasMic })
            assertEquals(0, split.count { it.contains(360f, 150f) })
        }
    }

    @Test fun bothHalvesContainEachBoundaryPairWithIdenticalMenusAndShift() {
        val variants = listOf(KeysConfig(), KeysConfig(shift = true), KeysConfig(compact = true),
            KeysConfig(digits = false), KeysConfig(digits = false, secure = true, compact = true),
            KeysConfig(digits = false, caps = true, kind = "code"))
        for (ru in listOf(true, false)) for (variant in variants) {
            val c = variant.copy(ru = ru, mode = "split", gapDp = 96)
            val shared = if (ru) listOf("нг", "ро", "ит") else listOf("ty", "gh", "vb")
            val zones = layout(c, w = 720f)
            val rows = zones.groupBy { it.top }.values.filter { row -> row.count { it.key.letter } >= 3 }
            assertEquals(3, rows.size)
            for ((i, row) in rows.withIndex()) {
                val left = row.filter { it.right <= 312f }.takeLast(2)
                val right = row.filter { it.left >= 408f }.take(2)
                val expected = if (c.upper) shared[i].uppercase() else shared[i]
                assertEquals(expected, left.joinToString("") { it.key.value })
                assertEquals(left.map { it.key }, right.map { it.key })
                for (copy in left + right) {
                    val index = zones.indexOf(copy)
                    assertEquals(copy.key.value, KeysLayout.tap(zones, index, copy.x, true) { _, _ -> true })
                    assertEquals(c.secure, copy.key.options.isEmpty())
                }
            }
        }
    }

    @Test fun splitSwipeSelectsPhysicalCopiesPerLetterAndKeepsEndpoints() {
        for (ru in listOf(true, false)) {
            val zones = layout(KeysConfig(ru = ru, mode = "split", shift = true), w = 786f)
            val g = KeysSwipeGeometry(zones)
            fun point(z: Zone, t: Long) = TracePoint(z.x / g.unit, z.y / g.unit, t)
            val pairs = zones.filter { it.key.letter }.groupBy { it.key.value.single().lowercaseChar() }
                .filterValues { it.size == 2 }
            assertEquals(6, pairs.size)
            for (side in 0..1) {
                val path = pairs.values.mapIndexed { i, copies -> point(copies[(i + side) % 2], 80L * i) }
                val centers = g.centers(path)
                assertEquals(if (ru) 33 else 26, centers.size)
                for ((letter, p) in pairs.keys.zip(path))
                    assertEquals(p.x to p.y, centers.getValue(letter))
            }
            val (letter, copies) = pairs.entries.first()
            val origin = point(copies[1], 0)
            val crossed = point(copies[0], 50)
            val path = listOf(origin.copy(x = origin.x + .28f), crossed, point(zones.first(), 100))
            assertEquals(origin.x to origin.y, g.centers(path).getValue(letter))
            assertEquals(origin.x to origin.y, g.centers(path.reversed()).getValue(letter))
        }
    }

    @Test fun predictorReadsWordsOnEitherCopyOfTheRealSplitLayout() {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        val predictor = Predict { File(assets, it).inputStream() }
        for (ru in listOf(true, false)) {
            val zones = layout(KeysConfig(ru = ru, mode = "split"), w = 768f)
            val g = KeysSwipeGeometry(zones)
            val words = if (ru) listOf("гитара", "трон", "ёжик") else listOf("bright", "night", "typing")
            for (word in words) for (right in listOf(false, true)) {
                val path = word.mapIndexed { i, ch ->
                    val copies = zones.filter { it.key.value == ch.toString() }
                    val z = if (right) copies.last() else copies.first()
                    TracePoint(z.x / g.unit, z.y / g.unit, 80L * i)
                }
                val choices = predictor.swipe(path, g.centers(path), "", ru, mapOf(word to 20), "normal")
                assertEquals(word, choices.firstOrNull())
            }
        }
    }

    @Test fun touchZonesNeverOverlapAndAlwaysHaveAccessibleLabels() {
        for (mode in listOf("normal", "left", "right", "split")) for (page in 0..2) {
            val c = KeysConfig(mode = mode)
            val keys = layout(c, page)
            for (z in keys) {
                assertEquals(1, keys.count { it.contains(z.x, z.y) })
                assertTrue(z.left >= 0f && z.right <= 360.001f)
                assertTrue(z.key.description(c).isNotBlank())
                if (mode == "left") assertTrue(z.right <= 303f)
                if (mode == "right") assertTrue(z.left >= 57f)
            }
        }
    }

    @Test fun secureRestoresDirectKeysAndOmitsAllHoldOptions() {
        val c = KeysConfig(secure = true, globe = "hidden", compact = true, mode = "split")
        assertTrue(layout(c).none { it.hasMic || it.key.options.isNotEmpty() })
        assertTrue(layout(c).map { it.key.value }.containsAll(listOf(":lang", "ъ", "ё")))
    }

    @Test fun phoneAndNumberHonorInputType() {
        val number = KeysConfig(kind = "number")
        assertEquals(("1234567890".map { it.toString() } + listOf(":del", ":enter")),
            layout(number).map { it.key.value })
        assertTrue(layout(number.copy(signed = true)).any { it.key.value == "-" })
        assertTrue(layout(number.copy(decimal = true)).any { it.key.value == "." })
        assertTrue(layout(number.copy(kind = "phone")).map { it.key.value }.containsAll(listOf("+", "#", "*")))
    }

    @Test fun dynamicTouchIsConfinedToBoundaryAndCannotCrossSplit() {
        val zones = layout()
        val i = zones.indexOfFirst { it.key.value == "й" }
        val z = zones[i]
        assertEquals("й", KeysLayout.tap(zones, i, z.x, true) { _, _ -> error("center") })
        assertEquals("й", KeysLayout.tap(zones, i, z.right - z.width * .16f, true) { _, _ -> true })
        assertEquals("ц", KeysLayout.tap(zones, i, z.right - 1f, true) { _, _ -> true })
        assertEquals("й", KeysLayout.tap(zones, i, z.right - 1f, false) { _, _ -> true })
        val split = layout(KeysConfig(mode = "split"))
        val edge = split.indexOfFirst { it.key.value == "г" }
        assertEquals("г", KeysLayout.tap(split, edge, split[edge].right - 1f, true) { _, _ -> true })
    }
}
