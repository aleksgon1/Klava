package ru.lad.ime

internal data class SwipeScore(val word: String, val score: Float, val deviation: Float = 0f)

/**
 * Score geometry once per part, then let all surviving prefixes compete on the
 * next part. Exclude distant alternatives so a predictable suffix cannot
 * override an unambiguous gesture. The candidate lists die with the input field.
 */
internal object PredictGesture {
    private const val WIDTH = 4
    private const val MARGIN = 4.2f
    private data class Path(val left: String, val score: Float, val choices: List<List<String>>)

    fun decode(
        count: Int, context: String, strokes: (Int) -> List<SwipeScore>,
        relevance: (left: String, first: Boolean) -> (String) -> Float
    ): List<List<String>> {
        if (count !in 1..32) return emptyList()
        var beam = listOf(Path(context.takeLast(320), 0f, emptyList()))
        for (i in 0 until count) {
            val candidates = strokes(i)
            if (candidates.isEmpty()) return emptyList()
            val next = ArrayList<Path>(WIDTH * WIDTH)
            for ((rank, path) in beam.withIndex()) {
                val bonus = relevance(path.left, rank == 0)
                val ranked = candidates.map { it.copy(score = it.score + .62f * bonus(it.word.lowercase())) }
                    .sortedByDescending { it.score }
                for (winner in ranked.take(WIDTH)) {
                    if (ranked.first().score - winner.score > MARGIN) break
                    val row = listOf(winner.word) + ranked.asSequence().map { it.word }
                        .filter { it != winner.word }.take(2).toList()
                    val left = (path.left.trimEnd() + " " + winner.word).takeLast(320)
                    next += Path(left, path.score + winner.score, path.choices + listOf(row))
                }
            }
            if (next.isEmpty()) return emptyList()
            next.sortByDescending { it.score }
            beam = next.take(WIDTH).takeWhile { next.first().score - it.score <= MARGIN }
        }
        return beam.first().choices
    }

    val spellings = LayoutSwitch.brands.values.associateWith { 1 }

    /** Keep physical positions, including both copies on an unfolded phone. */
    fun opposite(map: Map<Char, Pair<Float, Float>>): Map<Char, Pair<Float, Float>> {
        fun convert(source: Map<Char, Pair<Float, Float>>) = buildMap {
            for ((key, pos) in source) {
                val alt = LayoutSwitch.alternate(key.lowercaseChar().toString()).singleOrNull() ?: continue
                if (alt.isLetter() || alt == '\'') put(alt, pos)
            }
        }
        val primary = convert(map)
        return if (map is SwipeCenters) SwipeCenters(primary, convert(map.left), convert(map.right))
            else primary
    }
}
