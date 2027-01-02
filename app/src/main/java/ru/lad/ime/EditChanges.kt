package ru.lad.ime

/** A comparison never writes through to the input connection. All offsets
 * refer to the original text until the mixed preview is rendered. */
internal class EditChanges(private val source: String, proposal: String, layout: Boolean = false) {
    data class Change(val start: Int, val end: Int, val replacement: String)
    data class Preview(val text: String, val start: Int, val end: Int)
    val changes = if (layout) layoutChanges(proposal) else changes(proposal)
    private val restored = BooleanArray(changes.size)
    fun restored(index: Int) = restored[index]
    fun toggle(index: Int) { restored[index] = !restored[index] }

    // LayoutSwitch preserves all whitespace, so even adjacent repairs can be
    // reviewed independently without relying on unchanged words as anchors.
    private fun layoutChanges(output: String): List<Change> {
        val token = Regex("""\S+""")
        val left = token.findAll(source)
        val right = token.findAll(output)
        return left.zip(right).mapNotNull { (a, b) ->
            if (a.value == b.value) null else Change(a.range.first, a.range.last + 1, b.value)
        }.toList()
    }

    fun render(selected: Int): Preview {
        var start = 0
        var end = 0
        var cursor = 0
        val text = buildString {
            changes.forEachIndexed { i, edit ->
                append(source, cursor, edit.start)
                if (selected == i) start = length
                if (restored[i]) append(source, edit.start, edit.end) else append(edit.replacement)
                if (selected == i) end = length
                cursor = edit.end
            }
            append(source, cursor, source.length)
        }
        return Preview(text, start, end)
    }

    private fun changes(output: String): List<Change> {
        val left = word.findAll(source).toList()
        val right = word.findAll(output).toList()
        val result = mutableListOf<Change>()
        var start = 0
        var pos = 0
        fun gap(end: Int, next: Int) {
            val old = source.substring(start, end)
            val replacement = output.substring(pos, next)
            if (old == replacement) return
            // Do not couple a dropped parenthetical (including both commas)
            // to an immediately following change to an amount, date or name.
            val intro = aside.find(old)
            if (intro != null && replacement.firstOrNull()?.isWhitespace() == true &&
                !aside.containsMatchIn(replacement)) {
                val cut = start + intro.value.length
                result += Change(start, cut, "")
                if (source.substring(cut, end) != replacement) result += Change(cut, end, replacement)
            } else result += Change(start, end, replacement)
        }
        anchors(left.map { it.value.lowercase() }, right.map { it.value.lowercase() }) { i, j ->
            val x = left[i]
            val y = right[j]
            // Restore the casing of a sentence opener with its removed prefix.
            if (x.value == y.value) gap(x.range.first, y.range.first)
            else gap(x.range.last + 1, y.range.last + 1)
            start = x.range.last + 1
            pos = y.range.last + 1
        }
        gap(source.length, output.length)
        return result
    }

    private companion object {
        val word = Regex("""[\p{L}\p{M}\p{N}]+(?:[-’'][\p{L}\p{M}\p{N}]+)*""")
        val aside = Regex("""^\s*,\s*[^,;.!?…\r\n]{1,64},(?=\s)""")

        private fun anchors(a: List<String>, b: List<String>, match: (Int, Int) -> Unit) {
            var first = 0
            while (first < minOf(a.size, b.size) && a[first] == b[first]) {
                match(first, first)
                first++
            }
            var endA = a.size
            var endB = b.size
            while (endA > first && endB > first && a[endA - 1] == b[endB - 1]) {
                endA--
                endB--
            }
            val n = endA - first
            val m = endB - first
            // Keep the LCS table bounded on the IME thread. If a very large
            // middle cannot be aligned, it remains reversible as a single gap.
            if (n > 0 && m > 0 && n.toLong() * m <= 1_500_000) {
                val stride = m + 1
                val lcs = ShortArray((n + 1) * stride)
                for (i in n - 1 downTo 0) {
                    for (j in m - 1 downTo 0) {
                        val k = i * stride + j
                        lcs[k] = if (a[first + i] == b[first + j]) (lcs[k + stride + 1] + 1).toShort()
                                 else maxOf(lcs[k + 1], lcs[k + stride])
                    }
                }
                var i = 0
                var j = 0
                while (i < n && j < m) {
                    val k = i * stride + j
                    if (a[first + i] == b[first + j]) {
                        match(first + i, first + j)
                        i++
                        j++
                    } else if (lcs[k + stride] >= lcs[k + 1]) i++ else j++
                }
            } else if (endA == endB) {
                for (i in first until endA) if (a[i] == b[i]) match(i, i)
            }
            while (endA < a.size) match(endA++, endB++)
        }
    }
}
