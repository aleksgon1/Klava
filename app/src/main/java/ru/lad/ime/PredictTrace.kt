package ru.lad.ime

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class TracePoint(val x: Float, val y: Float, val time: Long)

/** Coordinates are in key widths, including the gap on a split keyboard. */
internal class PredictTrace(private val db: PredictLexicon) {
    private companion object {
        const val N = 32
        const val BAND = 5
        const val LIMIT = 48
    }

    private val ax = FloatArray(N)
    private val ay = FloatArray(N)
    private var tx = FloatArray(24)
    private var ty = FloatArray(24)
    private var lengths = FloatArray(24)
    private val bx = FloatArray(N)
    private val by = FloatArray(N)
    private val fromGesture = FloatArray(N)
    private val fromWord = FloatArray(N)
    private var row = FloatArray(N + 1)
    private var nextRow = FloatArray(N + 1)
    private val f = FloatArray(SwipeNet.FEATURES)

    private fun sq(x: Float, y: Float) = x * x + y * y

    // Arc-length interpolation. A pause or a repeated letter has no spatial length.
    private fun sample(
        x: FloatArray, y: FloatArray, dist: FloatArray, size: Int, outX: FloatArray, outY: FloatArray
    ) {
        var left = 0
        for (i in 0 until N) {
            val t = dist[size - 1] * i / (N - 1)
            while (left < size - 2 && dist[left + 1] < t) left++
            val width = dist[left + 1] - dist[left]
            val fraction = if (width < 1e-6f) 0f else ((t - dist[left]) / width).coerceIn(0f, 1f)
            outX[i] = x[left] + fraction * (x[left + 1] - x[left])
            outY[i] = y[left] + fraction * (y[left + 1] - y[left])
        }
    }

    private fun initialize(points: List<TracePoint>): Float {
        val x = FloatArray(points.size)
        val y = FloatArray(points.size)
        val dist = FloatArray(points.size)
        for ((i, p) in points.withIndex()) {
            x[i] = p.x
            y[i] = p.y
            if (i > 0) dist[i] = dist[i - 1] + sqrt(sq(x[i] - x[i - 1], y[i] - y[i - 1]))
        }
        sample(x, y, dist, points.size, ax, ay)
        return dist.last()
    }

    /** Banded time warping plus directed distances for missed keys and extra turns. */
    private fun warp(bx: FloatArray, by: FloatArray): Float {
        fromGesture.fill(Float.POSITIVE_INFINITY)
        fromWord.fill(Float.POSITIVE_INFINITY)
        row.fill(Float.POSITIVE_INFINITY)
        row[0] = 0f
        for (i in 0 until N) {
            val start = max(0, i - BAND)
            val end = min(N - 1, i + BAND)
            nextRow[start] = Float.POSITIVE_INFINITY
            if (end + 2 <= N) nextRow[end + 2] = Float.POSITIVE_INFINITY
            for (j in start..end) {
                val cost = sq(ax[i] - bx[j], ay[i] - by[j])
                nextRow[j + 1] = cost + min(row[j], .035f + min(row[j + 1], nextRow[j]))
                fromGesture[i] = min(fromGesture[i], cost)
                fromWord[j] = min(fromWord[j], cost)
            }
            val swap = row
            row = nextRow
            nextRow = swap
        }
        return sqrt(row[N] / N)
    }

    private class Candidate {
        var size = 0
        var shown = ""
        var weight = 0
        var frequency = 0
        var length = 0f
        var distinct = 0
        var deviation = 0f
        var rough = Float.POSITIVE_INFINITY
        var x = FloatArray(24)
        var y = FloatArray(24)
        var dist = FloatArray(24)
    }

    // Feature order is shared with tools/swipe_train.py. No word ID, language,
    // frequency or personal data enters the geometry network.
    private fun geometry(c: Candidate, length: Float): Float {
        sample(c.x, c.y, c.dist, c.size, bx, by)
        val dtw = warp(bx, by)
        c.deviation = dtw
        val x0 = ax[0] - bx[0]
        val y0 = ay[0] - by[0]
        val x1 = ax.last() - bx.last()
        val y1 = ay.last() - by.last()
        val endpoints = sq(x0, y0) + sq(x1, y1)
        if (dtw > 1.55f) return Float.NEGATIVE_INFINITY
        val net = db.swipeNet ?: return -12f * (dtw + .19f * endpoints)
        val err = length - c.length
        f[0] = sqrt(sq(x0, y0))
        f[1] = sqrt(sq(x1, y1))
        f[2] = endpoints
        f[3] = abs(x0) + abs(x1)
        f[4] = abs(y0) + abs(y1)
        f[5] = err / (c.length + 1f)
        f[6] = abs(f[5])
        f[7] = abs(err)
        f[8] = length
        f[9] = c.length
        f[10] = c.distinct.toFloat()
        var dx = 0f
        var dy = 0f
        var error = 0f
        var peak = 0f
        for (i in 0 until N) {
            val x = ax[i] - bx[i]
            val y = ay[i] - by[i]
            dx += x
            dy += y
            val d = sqrt(sq(x, y))
            error += d
            peak = max(peak, d)
        }
        dx /= N
        dy /= N
        var residual = 0f
        for (i in 0 until N) residual += sqrt(sq(ax[i] - bx[i] - dx, ay[i] - by[i] - dy))
        f[11] = error / N
        f[12] = peak
        f[13] = sqrt(sq(dx, dy))
        f[14] = residual / N
        f[15] = dtw
        f[16] = sqrt(fromGesture.sum() / N)
        f[17] = sqrt(fromWord.sum() / N)
        f[18] = sqrt(fromGesture.max())
        f[19] = sqrt(fromWord.max())
        var angle = 0f
        for (i in 0 until N - 2) {
            val a = ax[i + 2] - ax[i]
            val b = ay[i + 2] - ay[i]
            val u = bx[i + 2] - bx[i]
            val v = by[i + 2] - by[i]
            val mismatch = 1f - (a * u + b * v) / max(1e-6f, sqrt(sq(a, b) * sq(u, v)))
            if (i == 0) f[20] = mismatch
            if (i == N - 3) f[21] = mismatch
            angle += mismatch
        }
        f[22] = angle / (N - 2)
        f[23] = dtw / (length + 3f)
        return net.score(f)
    }

    /** Keep the most plausible paths before running warping and neural inference. */
    // A dense bucket of uncommon inflections must not evict the best common
    // words before the more accurate path comparison has seen them.
    private val candidates = Array(LIMIT) { Candidate() }
    private var worst = 0
    private var used = 0

    private fun offer(
        word: String, shown: String, weight: Int, length: Float, count: Int, frequency: Int, popularity: Float
    ) {
        val last = word.lastIndex
        val total = lengths[last]
        if (total < .25f || total > 3.8f + 1.9f * length || length > 3.8f + 1.65f * total) return
        val endpoints = sq(tx[0] - ax[0], ty[0] - ay[0]) + sq(tx[last] - ax.last(), ty[last] - ay.last())
        if (endpoints > 4f) return
        val prior = (popularity - 6f).coerceAtLeast(0f)
        var rough = 2.56f * endpoints - .24f * prior - (if (weight >= 2) 2.5f else 0f)
        // Remaining squared distances can only increase the coarse cost.
        if (used == LIMIT && rough >= candidates[worst].rough) return
        var k = 0
        for (i in 3..27 step 3) {
            val t = total * i / (N - 1)
            while (k < last - 1 && lengths[k + 1] < t) k++
            val p = (t - lengths[k]) / max(.000001f, lengths[k + 1] - lengths[k])
            val x = tx[k] + p * (tx[k + 1] - tx[k])
            val y = ty[k] + p * (ty[k + 1] - ty[k])
            rough += sq(x - ax[i], y - ay[i])
            if (used == LIMIT && rough >= candidates[worst].rough) return
        }
        val index = if (used < LIMIT) used++ else worst
        val item = candidates[index]
        item.size = word.length
        item.shown = shown
        item.weight = weight
        item.frequency = frequency
        item.rough = rough
        item.length = total
        item.distinct = count
        // A slot can be displaced many times while scanning the dictionary.
        // Exchange the raw path buffers and resample only the final survivors.
        tx = item.x.also { item.x = tx }
        ty = item.y.also { item.y = ty }
        lengths = item.dist.also { item.dist = lengths }
        if (used == LIMIT) {
            worst = 0
            for (i in 1 until LIMIT) if (candidates[i].rough > candidates[worst].rough) worst = i
        }
    }

    fun decode(
        points: List<TracePoint>, keyboard: Map<Char, Pair<Float, Float>>,
        personal: Map<String, Int>, context: (String) -> Float
    ): List<String> = ranked(points, keyboard, personal, 3, context).map { it.word }

    fun ranked(
        points: List<TracePoint>, keyboard: Map<Char, Pair<Float, Float>>,
        personal: Map<String, Int>, limit: Int, context: (String) -> Float
    ): List<SwipeScore> {
        if (points.size !in 2..8192 || points.any { !it.x.isFinite() || !it.y.isFinite() }) return emptyList()
        val length = initialize(points)
        if (!length.isFinite() || length < .4f) return emptyList()
        used = 0
        val split = keyboard as? SwipeCenters
        val centers = arrayOfNulls<Pair<Float, Float>>(db.alphabet.maxOf { it.code } + 1)
        val other = centers.copyOf()
        for ((raw, pos) in keyboard) {
            val ch = raw.lowercaseChar()
            if (ch in db.alphabet && ch.code < centers.size) centers[ch.code] = pos
        }
        if (split != null) for ((ch, right) in split.right) {
            if (ch.code >= centers.size) continue
            val alternate = if (centers[ch.code] == right) split.left[ch] else right
            if (alternate != null && points.any { sq(it.x - alternate.first, it.y - alternate.second) < 2.25f })
                other[ch.code] = alternate
        }
        if ('ё'.code < centers.size) {
            if (centers['ё'.code] == null) centers['ё'.code] = centers['е'.code]
            if (centers['ъ'.code] == null) centers['ъ'.code] = centers['ь'.code]
        }
        fun nearest(point: TracePoint): Array<Pair<Float, Float>?> {
            val out = centers.copyOf()
            fun dist(pos: Pair<Float, Float>) = sq(pos.first - point.x, pos.second - point.y)
            for (ch in db.alphabet) {
                val p = centers[ch.code] ?: continue
                val q = other[ch.code]
                out[ch.code] = if (q != null && dist(q) < dist(p)) q else p
            }
            val selected = db.alphabet.filter { ch ->
                val pos = out[ch.code]
                pos != null && dist(pos) < 2.56f
            }.toList().sortedBy { dist(out[it.code]!!) }.take(6)
            for (ch in db.alphabet) if (ch !in selected) out[ch.code] = null
            return out
        }
        val start = nearest(points.first())
        val end = nearest(points.last())
        val starts = db.alphabet.filter { start[it.code] != null || (it == 'ё' && start['е'.code] != null) }
        val ends = db.alphabet.filter { end[it.code] != null || (it == 'ё' && end['е'.code] != null) }

        val distinctYo = 'ё'.code < centers.size && centers['ё'.code] != centers['е'.code]
        fun test(
            word: String, shown: String, weight: Int, frequency: Int = 0,
            popularity: Float = if (frequency == 0) db.popularity(word) else 0f
        ) {
            val alias = distinctYo && 'ё' in word
            // A single gesture may use both halves. Branch for up to four
            // ambiguous inner keys, but only if the gesture passed both copies.
            var paths = 1
            if (split != null) for (i in 1 until word.lastIndex) {
                if (other[word[i].code] != null) paths *= 2
                if (paths == 16) break
            }
            for (variant in 0 until (if (alias) paths * 2 else paths)) {
                var bits = variant % paths
                var count = 1
                var valid = true
                for (i in word.indices) {
                    val ch = if (variant >= paths && word[i] == 'ё') 'е' else word[i]
                    val pos = when {
                        i == 0 -> start[ch.code]
                        i == word.lastIndex -> end[ch.code]
                        bits == 0 || other[ch.code] == null -> centers[ch.code]
                        else -> {
                            val alternate = bits and 1 != 0
                            bits = bits ushr 1
                            if (alternate) other[ch.code] else centers[ch.code]
                        }
                    }
                    if (pos == null) {
                        valid = false
                        break
                    }
                    tx[i] = pos.first
                    ty[i] = pos.second
                    if (i > 0) {
                        val step = sqrt(sq(tx[i] - tx[i - 1], ty[i] - ty[i - 1]))
                        lengths[i] = lengths[i - 1] + step
                        if (step > .001f) count++
                    }
                }
                if (valid) offer(word, shown, weight, length, count, frequency, popularity)
            }
        }

        // Personal entries belong only to this snapshot. They retain the user's casing.
        val local = personal.entries.associateBy { it.key.lowercase() }
        for ((word, entry) in local) {
            if (word.length in 2..24 && word.first() in starts && word.last() in ends &&
                word.all { it in db.alphabet }) test(word, entry.key, entry.value)
        }
        for (first in starts) for (last in ends) for (entry in db.trajectories(first, last)) {
            val word = entry.word
            if (word !in local) test(word, word, 0, popularity = entry.popularity)
        }
        // Rank in exactly the same order as the two coarse dictionaries.
        // Only final scores need to survive reuse of the 48 path buffers.
        val top = mutableListOf<SwipeScore>()
        rankSurvivors(length, top, limit, context)
        used = 0
        db.forms?.candidates(points, ax, ay, length, centers, start, end) { shown, frequency ->
            if (shown !in local) {
                val path = if ('-' in shown || '\'' in shown)
                    shown.replace("-", "").replace("'", "") else shown
                if (path.length in 2..24) test(path, shown, 0, frequency)
            }
        }

        rankSurvivors(length, top, limit, context)
        return top
    }

    private fun rankSurvivors(
        length: Float, top: MutableList<SwipeScore>, limit: Int, context: (String) -> Float
    ) {
        for (i in 0 until used) {
            val item = candidates[i]
            val shape = geometry(item, length)
            if (!shape.isFinite()) continue
            val word = item.shown.lowercase()
            val prior = if (item.frequency > 0) ln(1f + item.frequency) else db.popularity(word)
            val personalLift = when {
                item.weight >= 2 -> 3.8f + ln(1f + item.weight.coerceAtMost(100))
                item.weight == 1 -> .55f
                else -> 0f
            }
            // Generated paradigms have far more near-identical paths than the core.
            val penalty = when {
                item.frequency == 0 -> 0f
                item.frequency < 6 -> 2.7f
                item.frequency < 15 -> 1.8f
                item.frequency < 500 -> 1.2f
                else -> .4f
            }
            // Let clear paths preserve rare words. When the gesture is
            // noisy, give everyday words more weight among similar paths.
            val uncertainty = ((item.deviation - .15f) * 2f).coerceIn(0f, 1f)
            val score = shape + (.44f + .27f * uncertainty) * (prior - 7f) + .62f * context(word) +
                personalLift - penalty
            if (top.size == limit && score <= top.last().score) continue
            val existing = top.indexOfFirst { it.word.equals(item.shown, ignoreCase = true) }
            if (existing >= 0) {
                if (score <= top[existing].score) continue
                top.removeAt(existing)
            }
            val position = top.indexOfFirst { score > it.score }
            top.add(if (position == -1) top.size else position, SwipeScore(item.shown, score, item.deviation))
            if (top.size > limit) top.removeAt(limit)
        }
    }
}
