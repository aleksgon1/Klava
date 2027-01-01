package ru.lad.ime

/** Main-thread state. An acoustic pause confirms words, not necessarily a sentence. */
internal class SentenceBuffer(private val spaces: Boolean, private val repairs: Boolean = false) {
    companion object {
        fun needsGap(left: String, part: String) =
            part.isNotEmpty() && left.isNotEmpty() && !part.first().isWhitespace() &&
                !left.last().isWhitespace() && left.last() !in "([«@#/-_" &&
                part.first() !in ".,?!:;)%/-_…"
    }

    data class Step(val commit: String, val preview: String, val request: String?,
                    val changes: List<Repair> = emptyList())
    private var stable = ""
    private var hypothesis = ""
    private val answers = mutableMapOf<String, String>()
    private val approved = mutableMapOf<String, List<Repair>>()

    private fun join(part: String) =
        if (spaces && needsGap(stable, part)) "$stable $part" else stable + part

    fun input(part: String, confirmed: Boolean) {
        if (confirmed) stable = join(part)
        hypothesis = if (confirmed) "" else part
    }

    fun answer(source: String, result: String, changes: List<Repair> = emptyList()) {
        answers[source] = result.ifBlank { source }
        if (changes.isNotEmpty()) approved[source] = changes
    }

    fun step(ending: Boolean, fallback: Boolean): Step {
        // Never let a long backlog push the confirmed draft out of the editor's verified window.
        if (!ending && (fallback || stable.length > 750)) {
            val commit = renderFallback(stable)
            stable = ""
            answers.clear()
            approved.clear()
            return Step(commit, hypothesis, null)
        }
        val raw = join(hypothesis)
        val ranges = Concise.spans(raw, ending, repairs)
        val pieces = ranges.map { raw.substring(it) }
        answers.keys.retainAll(pieces.toSet())
        approved.keys.retainAll(answers.keys)
        val result = StringBuilder()
        val edits = mutableListOf<Repair>()
        var cursor = 0
        var boundary = 0
        var cut = 0
        var next: String? = null
        for ((index, range) in ranges.withIndex()) {
            val source = pieces[index]
            val answer = answers[source] ?: if (fallback) Fillers.clean(source).ifBlank { source } else null
            if (answer == null && next == null) next = source
            result.append(raw, cursor, range.first)
            val offset = result.length
            approved[source]?.forEach { edits.add(it.copy(start = it.start + offset, end = it.end + offset)) }
            result.append(answer ?: source)
            cursor = range.last + 1
            // Only retire an unbroken prefix confirmed by BOTH models.
            // A pause can insert a false full stop just before «Нет, в пятницу».
            // Keep one sentence revisable until the next confirmed audio or Stop.
            if (next == null && cursor <= stable.length && (!repairs || ending || cursor < stable.length)) {
                boundary = cursor
                cut = result.length
            }
        }
        result.append(raw, cursor, raw.length)
        if (ending && next == null) {
            stable = ""
            hypothesis = ""
            return Step(result.toString(), "", null, edits)
        }
        if (boundary != 0) stable = stable.substring(boundary).trimStart()
        val pending = edits.filter { it.start >= cut }.map { it.copy(start = it.start - cut, end = it.end - cut) }
        val remaining = result.substring(cut)
        val preview = if (pending.isEmpty()) remaining else Repairs.render(remaining, pending, emptySet())
        return Step(result.substring(0, cut), preview.trimStart(), next, edits.filter { it.end <= cut })
    }

    private fun renderFallback(raw: String): String = buildString {
        var pos = 0
        for (range in Concise.spans(raw, true, repairs)) {
            val source = raw.substring(range)
            append(raw, pos, range.first)
            val answer = answers[source] ?: Fillers.clean(source).ifBlank { source }
            append(approved[source]?.let { Repairs.render(answer, it, emptySet()) } ?: answer)
            pos = range.last + 1
        }
        append(raw, pos, raw.length)
    }
}
