package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RepairsTest {
    @Test fun sameCorrectionsOnPhoneAndDesktop() {
        val root = if (File("src/main/assets/predict").isDirectory) File("..") else File(".")
        val cases = File(root, "tools/repairs_test.tsv").readLines().filter { it.isNotBlank() }
        assertTrue(cases.isNotEmpty())
        for (line in cases) {
            val (spoken, accepted, restored, count) = line.split('\t')
            val repairs = Repairs.find(spoken)
            assertEquals(spoken, count.toInt(), repairs.size)
            assertEquals(spoken, accepted, Repairs.render(spoken, repairs, emptySet()))
            assertEquals(spoken, restored, Repairs.render(spoken, repairs, repairs.indices.toSet()))
            var end = 0
            for (r in repairs) {
                assertTrue(spoken, r.start >= end && r.end in (r.start+1)..spoken.length)
                assertTrue(spoken, r.before.isNotBlank() && r.after.isNotBlank())
                end = r.end
            }
        }
    }

    @Test fun dayAndHourCanBeUndoneIndependently() {
        for (spoken in listOf(
            "Встретимся во вторник, ой, в среду, в три… нет, в четыре часа дня.",
            "Встретимся во вторник, ой, в среду, в 3. Нет, в 4 часа дня."
        )) {
            val repairs = Repairs.find(spoken)
            assertEquals(2, repairs.size)
            assertEquals("Встретимся в среду, в 16:00.", Repairs.render(spoken, repairs, emptySet()))
            assertEquals("Встретимся во вторник, в 16:00.", Repairs.render(spoken, repairs, setOf(0)))
            assertEquals("Встретимся в среду, в 15:00.", Repairs.render(spoken, repairs, setOf(1)))
            assertEquals("Встретимся во вторник, в 15:00.", Repairs.render(spoken, repairs, setOf(0, 1)))
        }
    }

    @Test fun utf16RangesPreserveUnrelatedText() {
        val text = "📅  Встреча во вторник, ой, в среду!  👋"
        val repairs = Repairs.find(text)
        val r = repairs.single()
        assertEquals("во вторник, ой, в среду", text.substring(r.start, r.end))
        assertEquals("📅  Встреча в среду!  👋", Repairs.render(text, repairs, emptySet()))
        assertEquals("📅  Встреча во вторник!  👋", Repairs.render(text, repairs, setOf(0)))
    }
}
