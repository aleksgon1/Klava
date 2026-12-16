package ru.lad.ime

/** One-way speech-to-text formatting. A phrase can emit text, never an editor or device action. */
object Dictation {
    private val commands = mapOf(
        "точка с запятой" to ";", "semicolon" to ";",
        "точка" to ".", "period" to ".",
        "запятая" to ",", "comma" to ",",
        "вопросительный знак" to "?", "question mark" to "?",
        "восклицательный знак" to "!", "exclamation mark" to "!",
        "двоеточие" to ":", "colon" to ":",
        "многоточие" to "…", "ellipsis" to "…",
        "тире" to "—", "dash" to "—",
        "дефис" to "-", "hyphen" to "-",
        "новая строка" to "\n", "new line" to "\n",
        "плюс" to "+", "plus" to "+",
        "минус" to "−", "minus" to "−",
        "собака" to "@", "at sign" to "@",
        "решётка" to "#", "решетка" to "#", "hash sign" to "#",
        "открыть скобку" to "(", "open parenthesis" to "(",
        "закрыть скобку" to ")", "close parenthesis" to ")",
        "процент" to "%", "percent sign" to "%",
        "слеш" to "/", "слэш" to "/", "slash" to "/",
        "нижнее подчёркивание" to "_", "нижнее подчеркивание" to "_", "underscore" to "_"
    )
    private val maxWords = commands.keys.maxOf { phrase -> 1 + phrase.count { it == ' ' } }
    private val closing = setOf(".", ",", "?", "!", ":", ";", "…", ")", "%")
    private val opening = setOf("(", "@", "#")
    private val join = setOf("-", "/", "_")
    private val sentence = setOf(".", "?", "!", "…")
    private val lineBreak = Regex("""\r\n|[\r\n\u0085\u2028\u2029]""")
    // Retain numbers, addresses, apostrophes and word-internal hyphens when removing ASR punctuation.
    private val token = Regex(
        """(?i)(?:https?://|www\.)[^\s«»"]*[\p{L}\p{N}/#]|""" +
            """[\p{L}\p{N}._%+\-]+@[\p{L}\p{N}.\-]+\.[\p{L}]{2,}|""" +
            """[+−\-]?\p{N}+(?:[.,:/\-]\p{N}+)+|[+−\-]\p{N}+|""" +
            """[@#]?[\p{L}\p{M}\p{N}_]+(?:[’'‑\-][\p{L}\p{M}\p{N}_]+)*"""
    )

    private fun initial(value: String): String {
        if (value.isEmpty() || !value[0].isLowerCase() || value.any { it.isUpperCase() } ||
            '@' in value || value.startsWith("www.") || "://" in value) return value
        return value.replaceFirstChar { it.uppercaseChar() }
    }

    fun format(raw: String, mode: String, multi: Boolean, cap: Boolean): String {
        if (mode != "manual" && mode != "literal") {
            val text = lineBreak.replace(raw.trim(), "\n")
            // Preserve ASR punctuation and internal capitalization. No command expansion in auto.
            var lastEnd = 0
            val formatted = if (!cap) text else token.replace(text) { word ->
                val before = text.substring(lastEnd, word.range.first)
                val start = lastEnd == 0 || '\n' in before ||
                    (before.any { it in ".!?…" } && before.any { it.isWhitespace() })
                lastEnd = word.range.last + 1
                if (start) initial(word.value) else word.value
            }
            return if (multi) formatted else formatted.replace('\n', ' ')
        }
        val words = token.findAll(raw).map { it.value }.toList()
        if (words.isEmpty()) return ""
        val result = StringBuilder(raw.length)
        val lower = words.map { it.lowercase() }
        var capitalize = cap
        var attach = false
        var i = 0
        while (i < words.size) {
            var symbol: String? = null
            if (mode == "manual") {
                for (n in minOf(maxWords, words.size - i) downTo 1) {
                    val match = commands[lower.subList(i, i + n).joinToString(" ")] ?: continue
                    i += n
                    symbol = match
                    break
                }
            }
            if (symbol == "\n") {
                result.append(if (multi) '\n' else ' ')
                attach = true
                capitalize = cap
                continue
            }
            if (result.isNotEmpty() && !attach && symbol !in closing && symbol !in join) result.append(' ')
            if (symbol == null) {
                val word = words[i++]
                result.append(if (capitalize) initial(word) else word)
                capitalize = false
                attach = false
            } else {
                result.append(symbol)
                attach = symbol in opening || symbol in join
                if (symbol in sentence) capitalize = cap
                if (symbol == "@" || symbol == "#") capitalize = false
            }
        }
        return result.toString()
    }

    /** Keep the source for the next audio seam even if some of its words are hidden. */
    internal class Fragments(private val mode: String, private val clean: Boolean) {
        private var previous = ""

        fun next(raw: String, final: Boolean, overlap: Boolean, multi: Boolean, cap: Boolean): String {
            val source = format(raw, mode, multi, cap)
            val next = if (overlap) mergeOverlap(previous, source) else source
            if (!final) return next
            if (source.isNotBlank()) previous = source
            return if (clean && mode == "auto") Fillers.clean(next) else next
        }
    }

    /**
     * Only call for overlapping audio segments. Return the uncommitted suffix.
     * With no word timestamps a repeated word is ambiguous, so never discard an isolated
     * token, a run of the same word, or the second intentional instance after a shared prefix.
     */
    fun mergeOverlap(old: String, new: String): String {
        val next = new.trim()
        if (next.isEmpty() || old.isBlank()) return next
        val tail = token.findAll(old).map { it.value.lowercase() }.toList().takeLast(12)
        val head = token.findAll(next).take(13).toList()
        for (n in minOf(tail.size, head.size) downTo 2) {
            val suffix = tail.takeLast(n)
            if (suffix.all { it == suffix.first() }) continue
            if (suffix.indices.all { suffix[it] == head[it].value.lowercase() })
                return if (n == head.size) "" else next.substring(head[n].range.first)
        }
        return next
    }
}
