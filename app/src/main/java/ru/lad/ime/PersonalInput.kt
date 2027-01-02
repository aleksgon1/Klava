package ru.lad.ime

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** A compact profile, built when the dictionary changes. No surrounding text or field handles. */
internal class PersonalInput(val entries: List<Entry>) {
    private val manual = entries.filter { it.scope == "manual" && it.word.any(Char::isUpperCase) }
        .associate { it.word.lowercase() to it.word }
    private val substitutions = entries.filter { it.scope.startsWith("swap:") && it.weight >= 2 }
        .associate { it.scope.removePrefix("swap:") to it.word }
    private data class Scope(val ru: Boolean, val learnedProfile: String?)
    private val wordLists = ConcurrentHashMap<Scope, Map<String, Int>>()

    fun words(ru: Boolean, profile: String, learned: Boolean): Map<String, Int> {
        if (entries.isEmpty() || profile == "private" || profile == "code") return emptyMap()
        return wordLists.computeIfAbsent(Scope(ru, if (learned) profile else null)) {
            val swap = "swap:$profile:"
            val words = entries.filter { it.ru == ru && (it.scope == "manual" || learned &&
                (it.scope == profile || it.weight >= 2 && it.scope.startsWith(swap))) }
                .sortedBy { it.weight }.associate { it.word to it.weight }
            Collections.unmodifiableMap(words)
        }
    }

    private data class Follow(val entry: Entry, val previous: String?, val completion: String)
    // Only learned phrases of two or three words reach the dictionary.
    // Index once per snapshot, and only if phrase suggestions are enabled.
    private val phrases by lazy {
        val index = mutableMapOf<String, MutableList<Follow>>()
        for (e in entries) {
            if (e.weight < 2 || !e.scope.startsWith("phrase:")) continue
            val split = e.word.indexOf(' ')
            if (split < 0) continue
            val first = e.word.substring(0, split)
            val rest = e.word.substring(split + 1)
            index.getOrPut(first) { mutableListOf() }.add(Follow(e, null, rest))
            val next = rest.indexOf(' ')
            if (next >= 0) {
                val second = rest.substring(0, next)
                index.getOrPut(second) { mutableListOf() }.add(Follow(e, first, rest.substring(next + 1)))
            }
        }
        index
    }

    fun replace(text: String, profile: String, learned: Boolean): String {
        if (profile == "code" || profile == "private" || text.isBlank() ||
            (manual.isEmpty() && (!learned || substitutions.isEmpty())) || Technical.looksLikeCode(text)) return text
        return token.replace(text) { match ->
            val word = match.value
            val key = word.lowercase()
            val next = (if (learned) substitutions["$profile:$key"] else null) ?: manual[key]
            if (next == null || word.drop(1).any(Char::isUpperCase)) word else Words.mimic(next, word)
        }
    }

    fun context(profile: String, ru: Boolean, left: String): Map<String, Int> {
        if (profile == "code" || profile == "private" || phrases.isEmpty()) return emptyMap()
        val text = left.takeLast(120).trimEnd(' ', '\t').lowercase()
        if (text.isEmpty() || !text.last().isLetter()) return emptyMap()
        val split = text.lastIndexOf(' ')
        val matches = phrases[text.substring(split + 1)] ?: return emptyMap()
        val previous = if (split < 0) null else text.substring(text.lastIndexOf(' ', split - 1) + 1, split)
        val scope = "phrase:$profile"
        val result = mutableMapOf<String, Int>()
        for ((e, required, completion) in matches) {
            if (e.scope != scope || e.ru != ru || required != null && required != previous) continue
            val score = e.weight + if (required != null) 20 else 0
            result[completion] = maxOf(score, result[completion] ?: 0)
        }
        return result
    }

    companion object {
        // Accept a whole hyphenated name, never a fragment of it, a URL or an identifier.
        private val token = Regex("""(?<![^\s(«“"])[а-яёА-ЯЁa-zA-Z]+(?:[-’'][а-яёА-ЯЁa-zA-Z]+)*(?=[.!?,:;…»”")]*(?:\s|$))""")
        fun replacement(old: String, new: String): Boolean {
            val a = old.lowercase()
            val b = new.lowercase()
            if (a == b || a.length < 3 || b.length < 3 || !Predict.canLearn(old) || !Predict.canLearn(new)) return false
            if ((a[0] in 'a'..'z') != (b[0] in 'a'..'z')) return false
            val limit = if (minOf(a.length, b.length) >= 5) 2 else 1
            if (kotlin.math.abs(a.length - b.length) > limit) return false
            val cost = IntArray(b.length + 1) { it }
            for (i in a.indices) {
                var prev = cost[0]
                cost[0]++
                for (j in b.indices) {
                    val save = cost[j+1]
                    cost[j+1] = minOf(save+1, cost[j]+1, prev + if (a[i] == b[j]) 0 else 1)
                    prev = save
                }
            }
            return cost.last() <= limit
        }
    }
}

/** Track one deliberate correction. Only the old and replacement tokens may reach Room. */
internal data class EditWatch(
    val position: Int, val word: String, val prefix: String, val right: String
) {
    fun replacement(start: Int, left: String, rightText: String): String? {
        val n = start - position
        if (n !in 3..23 || n > left.length || right != rightText.take(12) || !left.dropLast(n).endsWith(prefix)) return null
        val value = left.takeLast(n)
        return value.takeIf { PersonalInput.replacement(word, it) }
    }

    companion object {
        fun start(at: Span, deleting: Boolean): EditWatch? {
            val selected = at.selected.isNotEmpty()
            if (!selected && !deleting) return null
            val old = if (selected) at.selected else Words.token(at.left)
            val left = if (selected) at.left else at.left.dropLast(old.length)
            val right = at.right
            if (old.length !in 3..23 || !Predict.canLearn(old) || Words.guarded(left + old) ||
                left.lastOrNull()?.let { it.isLetterOrDigit() || it in "@_/-." } == true ||
                right.firstOrNull()?.let { it.isLetterOrDigit() || it in "@_/-" } == true ||
                (right.startsWith('.') && right.getOrNull(1)?.isLetterOrDigit() == true)) return null
            val start = if (selected) at.start else at.start - old.length
            return if (start < 0) null else EditWatch(start, old, left.takeLast(12), right.take(12))
        }
    }
}

/** Only chain words actually accepted in the current field by this keyboard. */
internal class WordChain {
    private var suffix = ""
    fun clear() { suffix = "" }
    fun confirm(left: String, word: String): String? {
        if (!Predict.canLearn(word)) { clear(); return null }
        val key = word.lowercase()
        val previous = suffix
        val joined = previous.isNotEmpty() && left.endsWith(" ") &&
            left.dropLast(1).takeLast(previous.length).lowercase() == previous &&
            left.dropLast(1 + previous.length).lastOrNull()?.isLetterOrDigit() != true &&
            (previous.first() in 'a'..'z') == (key.first() in 'a'..'z')
        suffix = if (joined) previous.substringAfterLast(' ') + " " + key else key
        return if (joined) "$previous $key" else null
    }
}
