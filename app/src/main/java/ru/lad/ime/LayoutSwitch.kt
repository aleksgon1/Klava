package ru.lad.ime

/** Local, per-word QWERTY / ЙЦУКЕН conversion. The user confirms the preview. */
internal object LayoutSwitch {
    val brands = listOf(
        "GitHub", "Telegram", "YouTube", "WhatsApp", "Android", "Windows", "Linux",
        "Клавдия", "GigaAM", "ChatGPT", "Google", "OpenAI", "Python", "Qwen", "iPhone"
    ).associateBy { it.lowercase() }
    private const val latin = "\u0060qwertyuiop[]asdfghjkl;'zxcvbnm,.~QWERTYUIOP{}ASDFGHJKL:\"ZXCVBNM<>"
    private const val lower = "ёйцукенгшщзхъфывапролджэячсмитьбю"
    private val russian = lower + lower.uppercase()
    private val conversion = (latin + russian).zip(russian + latin).toMap()
    private val token = Regex("""\S+""")
    private val letters = Regex("""[A-Za-z\[\];',.]+|[А-Яа-яёЁ]+""")
    fun alternate(word: String): String = buildString(word.length) {
        for (c in word) append(conversion[c] ?: c)
    }

    fun fix(text: String): String {
        val lexicon = Store.predictor
        return fix(text) { key -> lexicon?.known(key, key.first() in lower) == true }
    }

    internal fun fix(text: String, known: (String) -> Boolean): String = token.replace(text) { match ->
        val value = match.value
        if (value.length !in 3..50) return@replace value
        val raw = value.trimStart { it in "«“(„" }
        val core = raw.trimEnd { it in "»”).,;:!?…" }
        if (core.length < 3 || core.lowercase() in brands || known(core.lowercase())) return@replace value
        for (part in listOf(core, raw)) {
            if (!letters.matches(part)) continue
            val variant = alternate(part)
            val key = variant.lowercase()
            if (key in brands || known(key))
                return@replace value.dropLast(raw.length) + (brands[key] ?: variant) + raw.drop(part.length)
        }
        value
    }
}
