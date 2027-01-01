package ru.lad.ime

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-edit fallback for unknown words, after the ordinary single-edit pass.
 * Index references to common words, never the mapped long tail. Queries have
 * their own scratch space so the index holds no typed text or personal data.
 */
internal class TypoSearch(private val db: PredictLexicon, words: Array<String>) {
    private val floor = if ('я' in db.alphabet) 350 else 850
    private val logFloor = ln(floor.toFloat())
    private val byLength = Array(25) { ArrayList<String>() }
    private val masks: Array<IntArray>
    private val adjacent = IntArray(32)

    // Each alphabet fits into 32 consecutive slots once ё and е are folded.
    private fun slot(c: Char) = (if (c == 'ё') 'е' else c).code and 31
    private fun bit(c: Char) = 1 shl slot(c)

    init {
        for (a in db.alphabet) for (b in db.alphabet) {
            if (a != 'ё' && b != 'ё' && db.neighbors(a, b))
                adjacent[slot(a)] = adjacent[slot(a)] or bit(b)
        }
        for (w in words) {
            if (w.length in 5..24 && db.frequency(w) >= floor && w.all { it in db.alphabet })
                byLength[w.length].add(w)
        }
        masks = Array(byLength.size) { n ->
            IntArray(byLength[n].size) { i -> mask(byLength[n][i]) }
        }
    }

    private fun mask(word: String): Int {
        var value = 0
        for (c in word) value = value or bit(c)
        return value
    }

    private fun limit(n: Int) = when {
        n >= 13 -> 4
        n >= 8 -> 3
        else -> 2
    }

    /**
     * Banded optimal string alignment. High digits count edits, low digits
     * break ties by keyboard distance. Even four edits cost less than 100
     * in the low digits. No candidate strings are constructed during search.
     */
    private fun distance(key: String, w: String, k: Int, table: IntArray): Int {
        val stride = key.length + 1
        val outside = (k + 1) * 100
        for (j in 0..k + 1) table[j] = j * 108
        for (i in 1..w.length) {
            val row = i * stride
            val prev = row - stride
            val begin = max(1, i - k)
            val end = min(key.length, i + k)
            table[row + begin - 1] = if (begin == 1) i * 108 else outside
            if (end < key.length) table[row + end + 1] = outside
            val target = slot(w[i - 1])
            val missing = if (i > 1 && w[i - 2] == w[i - 1]) 104 else 108
            var cheapest = outside
            for (j in begin..end) {
                val typed = slot(key[j - 1])
                val extra = if (j > 1 && key[j - 2] == key[j - 1]) 104 else 108
                val change = when {
                    typed == target -> 0
                    adjacent[target] and (1 shl typed) != 0 -> 105
                    else -> 112
                }
                var cost = min(table[prev + j - 1] + change,
                    min(table[prev + j] + missing, table[row + j - 1] + extra))
                if (i > 1 && j > 1 && target == slot(key[j - 2]) && typed == slot(w[i - 2]))
                    cost = min(cost, table[prev - stride + j - 2] + 103)
                table[row + j] = cost
                cheapest = min(cheapest, cost)
            }
            if (cheapest >= outside) return outside
        }
        return table[w.length * stride + key.length]
    }

    fun best(
        key: String, ctx: PredictModel.Context?, profile: String, capitalized: Boolean = false
    ): String? {
        if (key.length !in 5..24 || profile == "private" || profile == "code" ||
            key.any { it !in db.alphabet } || db.known(key)) return null
        // A prolonged ending ("hellooo") is often deliberate in chat.
        if (key.last() == key[key.lastIndex - 1] && key.last() == key[key.lastIndex - 2]) return null
        val maxEdits = limit(key.length)
        val high = min(24, key.length + maxEdits)
        val table = IntArray((high + 1) * (key.length + 1))
        val letters = mask(key)
        var best: String? = null
        var first = Float.NEGATIVE_INFINITY
        var second = Float.NEGATIVE_INFINITY
        for (n in max(5, key.length - maxEdits)..high) {
            val k = limit(min(n, key.length))
            if (key.length - n > k) continue
            val bucket = byLength[n]
            val bits = masks[n]
            for (i in bucket.indices) {
                // One edit can introduce or discard at most one distinct letter.
                val added = Integer.bitCount(bits[i] and letters.inv())
                val lost = Integer.bitCount(letters and bits[i].inv())
                if (added > k - max(0, key.length - n) || lost > k - max(0, n - key.length)) continue
                val word = bucket[i]
                val cost = distance(key, word, k, table)
                val edits = cost / 100
                if (edits !in 2..k) continue
                val penalty = cost % 100
                val context = ctx?.relevance(word) ?: 0f
                val prior = .38f * (db.popularity(word) - logFloor) + .48f * context +
                    .35f * Predict.profileWeight(word, profile)
                val aligned = slot(key[0]) == slot(word[0])
                // All typed letters survived, in order. Prefer filling gaps
                // over discarding letters to get a more frequent short word.
                val omissions = n - key.length == edits
                val score = prior + (if (omissions) 2.8f else 0f) -
                    .28f * penalty - .45f * (edits - 2) +
                    (if (aligned) .30f else 0f)
                if (score > first) {
                    second = first
                    first = score
                    // Short words and distant substitutions require stronger
                    // support. A weak winner still blocks the runner-up.
                    val short = min(n, key.length) <= 6
                    val threshold = (if (short) .35f else -.35f) +
                        (if (omissions) -.18f else .18f * max(0, penalty - 7 * edits))
                    // Preserve a possible proper name when the initial would
                    // change, except for a clear swap of the first two keys.
                    val sameInitial = aligned ||
                        (slot(key[1]) == slot(word[0]) && slot(key[0]) == slot(word[1]) &&
                            penalty <= 5 * edits)
                    // Without context, require cheap edits to shorten a word
                    // or to change a capitalized word at a sentence boundary.
                    val maxPenalty = when {
                        omissions || context >= 2f -> 10
                        capitalized && n <= key.length -> 5
                        edits >= 3 && n < 10 -> 5
                        n < key.length -> 6
                        short || n < 9 -> 7
                        else -> 10
                    }
                    best = if (prior >= threshold && penalty <= maxPenalty * edits &&
                        (!capitalized || sameInitial)) word else null
                } else second = max(second, score)
            }
        }
        return best?.takeIf { first - second >= 1f }
    }
}
