package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Fixed public phrases, independently evaluated with and without prefix noise. */
class PrefixProbeTest {
    private val root = if (File("src/main/assets/predict").isDirectory) File("..") else File(".")
    private val predict by lazy { Predict { File(root, "app/src/main/assets/$it").inputStream() } }

    @Test fun contextualCompletionsRetainTheLiteralSpelling() {
        for ((before, prefix, expected) in listOf(
            Triple("Доброе ", "утп", "утро"),
            Triple("Доброе ", "уи", "утро"),
            Triple("Как у тебя ", "дкл", "дела"),
            Triple("С днём ", "рождк", "рождения"),
            Triple("Good ", "Mpr", "Morning"),
            Triple("Good ", "mp", "morning"),
            Triple("See you ", "timor", "tomorrow")
        )) {
            val ru = prefix.first() in 'а'..'я'
            val options = predict.suggest(prefix, before, ru, emptyMap(), "normal")
            assertEquals(prefix, options.first())
            assertTrue("$before$prefix → $options", expected in options)
        }
        for (profile in listOf("code", "private"))
            assertTrue(predict.suggest("Mpr", "Good ", false, emptyMap(), profile).isEmpty())
        assertTrue(predict.suggest("Mpr", "https://", false, emptyMap(), "normal").isEmpty())
    }

    @Test fun aMisspelledPreviousWordCanStillPredictTheNextOne() {
        for ((before, wanted) in listOf("Добрле " to "утро", "Првиет " to "как", "Goid " to "morning")) {
            val ru = wanted.first() in 'а'..'я'
            val options = predict.suggest("", before, ru, emptyMap(), "normal")
            assertTrue("$before → $options", wanted in options)
        }
    }

    @Test fun weakSingleEditsRemainOptionalForNamesAndSlang() {
        for (w in listOf("Захар", "зумер", "Jaxon")) {
            val ru = w.first().lowercaseChar() in 'а'..'я'
            assertEquals(null, predict.correct(w, "", ru, emptyMap(), "normal"))
        }
    }

    @Test fun contextAndAdjacentLetters() {
        if (System.getenv("LAD_SWIPE_BENCH") != "1") return
        for (ru in listOf(true, false)) {
            val code = if (ru) "ru" else "en"
            val rows = if (ru) listOf("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю")
                else listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            val cases = File(root, "tools/predict_test_$code.tsv").readLines()
            assertEquals(500, cases.size)
            val model = PredictModel(File(root, "app/src/main/assets/predict/$code.bin").inputStream())
            var contexts = 0
            var beforeRepair = 0
            var afterRepair = 0
            var n = 0
            var exact = 0
            var drift = 0
            var plain = 0
            var typo = 0
            var tested = 0
            var wrong = 0
            for ((id, line) in cases.withIndex()) {
                val (context, target) = line.split('\t')
                fun near(input: String, index: Int): String {
                    val row = rows.first { input[index] in it }
                    val col = row.indexOf(input[index])
                    val left = col > 0 && (col == row.lastIndex || id % 2 == 0)
                    return input.replaceRange(index, index+1, row[col + (if (left) -1 else 1)].toString())
                }
                val last = context.substringAfterLast(' ')
                if (last.length >= 4 && last.all { ch -> rows.any { ch in it } }) {
                    val noisy = context.dropLast(last.length) + near(last, id % last.length) + " "
                    if (target in model.infer(noisy).best()) beforeRepair++
                    val corrected = predict.suggest("", noisy, ru, emptyMap(), "normal")
                    if (corrected.any { it.equals(target, true) }) afterRepair++
                    contexts++
                }
                if (target.length < 4 || target.any { ch -> rows.none { ch in it } }) continue
                val key = target.take(minOf(target.length - 1, 3 + id % 3))
                val miss = near(key, id % key.length)
                fun hit(prefix: String, before: String): Boolean {
                    val list = predict.suggest(prefix, before, ru, emptyMap(), "normal")
                    assertTrue(list.size <= 3 && list.distinct().size == list.size)
                    return list.any { it.equals(target, true) }
                }
                if (hit(key, "$context ")) exact++
                if (hit(miss, "$context ")) drift++
                if (hit(miss, "")) plain++
                n++
                if (target.length < 5) continue
                tested++
                val damaged = near(near(target, 1), target.lastIndex - 1)
                val replacement = predict.correct(damaged, "$context ", ru, emptyMap(), "normal")
                if (replacement?.equals(target, true) == true) typo++ else if (replacement != null) wrong++
            }
            println("prefix $code n=$n exact=$exact adjacent=$drift withoutContext=$plain tested=$tested twoEdits=$typo wrong=$wrong")
            println("prefix prior $code n=$contexts previousSlip=$beforeRepair recovered=$afterRepair")
            assertTrue(exact * 100 >= n * 48)
            assertTrue(drift > plain && drift * 3 > n)
            assertTrue(typo * 2 > tested && wrong * 10 < tested)
        }
    }
}
