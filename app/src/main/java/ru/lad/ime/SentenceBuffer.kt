package ru.lad.ime

/** Main-thread state. An acoustic pause confirms words, not necessarily a sentence. */
internal class SentenceBuffer(private val spaces: Boolean) {
    companion object {
        fun needsGap(left: String, part: String) =
            part.isNotEmpty() && left.isNotEmpty() && !part.first().isWhitespace() &&
                !left.last().isWhitespace() && left.last() !in "([«@#/-_" &&
                part.first() !in ".,?!:;)%/-_…"
    }

    data class Step(val commit: String, val preview: String, val request: String?)
    private var stable = ""
    private var hypothesis = ""
    private val answers = mutableMapOf<String, String>()

    private fun join(part: String) =
        if (spaces && needsGap(stable, part)) "$stable $part" else stable + part

    fun input(part: String, confirmed: Boolean) {
        if (confirmed) stable = join(part)
        hypothesis = if (confirmed) "" else part
    }

    fun answer(source: String, result: String) {
        answers[source] = result.ifBlank { source }
    }

    fun step(ending: Boolean, fallback: Boolean): Step {
        // Never let a long backlog push the confirmed draft out of the editor's verified window.
        if (!ending && (fallback || stable.length > 750)) {
            val commit = renderFallback(stable)
            stable = ""
            answers.clear()
            return Step(commit, hypothesis, null)
        }
        val raw = join(hypothesis)
        val ranges = Concise.spans(raw, ending)
        val pieces = ranges.map { raw.substring(it) }
        answers.keys.retainAll(pieces.toSet())
        if (ending && fallback) return Step(renderFallback(raw), "", null).also { stable = "" }
        val result = StringBuilder()
        var cursor = 0
        var boundary = 0
        var cut = 0
        var next: String? = null
        for ((index, range) in ranges.withIndex()) {
            val source = pieces[index]
            val answer = answers[source]
            if (answer == null && next == null) next = source
            result.append(raw, cursor, range.first).append(answer ?: source)
            cursor = range.last + 1
            // Only retire an unbroken prefix confirmed by BOTH models.
            if (next == null && cursor <= stable.length) {
                boundary = cursor
                cut = result.length
            }
        }
        result.append(raw, cursor, raw.length)
        if (ending && next == null) {
            stable = ""
            hypothesis = ""
            return Step(result.toString(), "", null)
        }
        if (boundary != 0) stable = stable.substring(boundary).trimStart()
        return Step(result.substring(0, cut), result.substring(cut).trimStart(), next)
    }

    private fun renderFallback(raw: String): String = buildString {
        var pos = 0
        for (range in Concise.spans(raw, true)) {
            val source = raw.substring(range)
            append(raw, pos, range.first)
            append(answers[source] ?: Fillers.clean(source).ifBlank { source })
            pos = range.last + 1
        }
        append(raw, pos, raw.length)
    }
}
