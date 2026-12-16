package ru.lad.ime

import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * KLX1 contains the long tail in addition to the hot TSV dictionaries.
 * The backing pages stay in the APK. No String, hash entry or path per form.
 * Absolute reads allow gesture and completion queries on different threads.
 */
internal class FormIndex(private val file: ByteBuffer, private val ru: Boolean) {
    private val letters = if (ru) "абвгдежзийклмнопрстуфхцчшщъыьэюяё-" else "abcdefghijklmnopqrstuvwxyz'-"
    private val n = letters.length
    private val directory = 16
    private val shapes = directory + (n * n + 1) * 4
    val count: Int
    private val offsets: Int
    private val words: Int

    init {
        file.order(ByteOrder.LITTLE_ENDIAN)
        require(file.limit() >= shapes)
        require(file.getInt(0) == 0x31584c4b && file.getInt(4) == n)
        count = file.getInt(8)
        require(count in 1..6000000)
        offsets = shapes + count * 4
        words = offsets + count * 4
        require(file.limit() - words in 5 * count..27 * count)
        require(file.limit() - words == file.getInt(12))
        require(edge(0) == 0 && edge(n * n) == count)
        for (i in 0 until n * n) require(edge(i) <= edge(i + 1))
    }

    private fun edge(i: Int) = file.getInt(directory + i * 4)
    private fun offset(i: Int) = words + file.getInt(offsets + i * 4)
    private fun size(at: Int) = file.get(at).toInt() and 255
    private fun weight(at: Int) = file.getShort(at + 1).toInt() and 65535
    private fun char(at: Int, j: Int) = letters[file.get(at + 3 + j).toInt()]
    private fun word(at: Int) = String(CharArray(size(at)) { char(at, it) })
    private fun fold(ch: Char) = if (ch == 'ё') 'е' else ch
    private fun id(ch: Char) = letters.indexOf(fold(ch))

    private fun compare(at: Int, key: String): Int {
        val len = size(at)
        for (j in 0 until min(len, key.length)) {
            val d = fold(char(at, j)) - fold(key[j])
            if (d != 0) return d
        }
        return min(0, len - key.length)
    }

    private fun start(bucket: Int, key: String): Int {
        var lo = edge(bucket)
        var hi = edge(bucket + 1)
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(offset(mid), key) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun frequency(key: String): Int {
        if (key.length !in 2..24) return 0
        val first = id(key.first())
        val last = id(key.last())
        if (first < 0 || last < 0) return 0
        val bucket = first * n + last
        var i = start(bucket, key)
        var alt = 0
        while (i < edge(bucket + 1)) {
            val at = offset(i++)
            if (size(at) != key.length || compare(at, key) != 0) break
            if (!ru || key.indices.all { char(at, it) == key[it] }) return weight(at)
            alt = max(alt, weight(at))
        }
        return alt
    }

    /** Bound work for common prefixes. No search on one- or two-letter taps. */
    fun matching(key: String, add: ((String, Int) -> Unit)? = null): Boolean {
        if (key.length !in 3..24) return false
        val first = id(key.first())
        if (first < 0) return false
        var any = false
        val best = IntArray(6)
        val scores = FloatArray(best.size)
        for (bucket in first * n until first * n + n) {
            var i = start(bucket, key)
            val stop = min(edge(bucket + 1), i + 48)
            while (i < stop) {
                val at = offset(i++)
                if (compare(at, key) != 0) break
                if (add == null) return true
                any = true
                val freq = weight(at)
                if (size(at) == key.length && (!ru || key.indices.all { char(at, it) == key[it] })) continue
                val extra = size(at) - key.length
                val score = freq / (1f + .25f * extra + .06f * extra * extra)
                var pos = scores.size
                while (pos > 0 && scores[pos-1] < score) {
                    if (pos < scores.size) {
                        scores[pos] = scores[pos-1]
                        best[pos] = best[pos-1]
                    }
                    pos--
                }
                if (pos < scores.size) {
                    scores[pos] = score
                    best[pos] = at
                }
            }
        }
        if (add != null) for (at in best) if (at != 0) add(word(at), weight(at))
        return any
    }

    /** Rank coarse path signatures first. Decode only a bounded number of words. */
    fun candidates(
        points: List<TracePoint>, ax: FloatArray, ay: FloatArray, length: Float,
        keys: Array<Pair<Float, Float>?>, start: Array<Pair<Float, Float>?>,
        end: Array<Pair<Float, Float>?>, emit: (String, Int) -> Unit
    ) {
        var xMin = Float.MAX_VALUE
        var yMin = Float.MAX_VALUE
        var xMax = -Float.MAX_VALUE
        var yMax = -Float.MAX_VALUE
        for (c in letters) {
            if (!c.isLetter() || c == 'ё') continue
            val p = keys[c.code] ?: continue
            xMin = min(xMin, p.first)
            yMin = min(yMin, p.second)
            xMax = max(xMax, p.first)
            yMax = max(yMax, p.second)
        }
        if (xMax <= xMin || yMax <= yMin) return
        val width = if (ru) 11f else 9f
        val sx = width / (xMax - xMin)
        val sy = 2.4f / (yMax - yMin)
        val lookup = FloatArray(4 * 64)
        val samples = intArrayOf(6, 12, 19, 25)
        val px = FloatArray(4) { (ax[samples[it]] - xMin) * sx }
        val py = FloatArray(4) { (ay[samples[it]] - yMin) * sy }
        var expected = length * (.78f * sx + .22f * sy) * 1.055f
        // A gesture crossing the hinge repeatedly spends much of its length
        // outside any key. Collapse only that interval before sampling the
        // continuous-layout index. Fine ranking still uses both physical copies.
        val gap = xMax - xMin - width
        if (gap > .8f) {
            val x = FloatArray(points.size)
            val y = FloatArray(points.size)
            val dist = FloatArray(points.size)
            val left = (width - 1f) * .5f
            for (i in points.indices) {
                val raw = points[i].x - xMin
                x[i] = raw - gap * ((raw - left) / (gap + 1f)).coerceIn(0f, 1f)
                y[i] = (points[i].y - yMin) * sy
                if (i == 0) continue
                val dx = x[i] - x[i - 1]
                val dy = y[i] - y[i - 1]
                dist[i] = dist[i - 1] + sqrt(dx * dx + dy * dy)
            }
            var i = 0
            for (k in samples.indices) {
                val target = dist.last() * samples[k] / ax.lastIndex
                while (i < dist.size - 2 && dist[i + 1] < target) i++
                val t = (target - dist[i]) / max(1e-6f, dist[i + 1] - dist[i])
                px[k] = x[i] + (x[i + 1] - x[i]) * t
                py[k] = y[i] + (y[i + 1] - y[i]) * t
            }
            expected = dist.last() * 1.055f
        }
        for (k in 0..3) {
            val x = px[k]
            val y = py[k]
            for (j in 0..63) {
                val dx = x - (j and 15) * width / 15f
                val dy = y - (j ushr 4) * .8f
                lookup[k * 64 + j] = dx * dx + dy * dy
            }
        }
        val lengthCost = FloatArray(256) {
            val diff = (it * .5f - expected) / (.85f + .15f * expected)
            diff * diff * 1.7f
        }
        fun distances(available: Array<Pair<Float, Float>?>, at: Int): FloatArray {
            val d = FloatArray(n) { 100f }
            for (c in letters) {
                if (!c.isLetter()) continue
                val p = available[c.code] ?: continue
                val dx = p.first - ax[at]
                val dy = p.second - ay[at]
                d[id(c)] = min(d[id(c)], dx * dx + dy * dy)
            }
            return d
        }
        val from = distances(start, 0)
        val to = distances(end, ax.lastIndex)
        val cap = if (ru) 480 else 256
        val ids = IntArray(cap)
        val cost = FloatArray(cap)
        var used = 0
        val bound = min(2.65f, from.min() + to.min() + 1.32f)
        // A fixed-size max heap. Most candidates cost five table reads and no allocations.
        for (a in from.indices) if (from[a] <= bound) for (b in to.indices) {
            val ep = from[a] + to[b]
            if (ep > bound) continue
            val bucket = a * n + b
            val stop = edge(bucket + 1)
            val base = 4.2f * ep
            for (i in edge(bucket) until stop) {
                val sig = file.getInt(shapes + i * 4)
                val score = base + lengthCost[sig and 255] + lookup[(sig ushr 8) and 63] +
                    lookup[64 + ((sig ushr 14) and 63)] + lookup[128 + ((sig ushr 20) and 63)] +
                    lookup[192 + (sig ushr 26)]
                if (used == cap && score >= cost[0]) continue
                var p: Int
                if (used < cap) {
                    p = used++
                    while (p > 0) {
                        val q = (p - 1) ushr 1
                        if (cost[q] >= score) break
                        ids[p] = ids[q]; cost[p] = cost[q]; p = q
                    }
                } else {
                    p = 0
                    while (p * 2 + 1 < used) {
                        var q = p * 2 + 1
                        if (q + 1 < used && cost[q + 1] > cost[q]) q++
                        if (cost[q] <= score) break
                        ids[p] = ids[q]; cost[p] = cost[q]; p = q
                    }
                }
                ids[p] = i
                cost[p] = score
            }
        }
        for (k in 0 until used) {
            val at = offset(ids[k])
            emit(word(at), weight(at))
        }
    }

    companion object {
        fun load(code: String, open: (String) -> InputStream, map: ((String) -> ByteBuffer)?): FormIndex? {
            val name = "predict/$code.klx"
            return try {
                val data = map?.invoke(name) ?: open(name).use { stream ->
                    if (stream is FileInputStream)
                        stream.channel.map(FileChannel.MapMode.READ_ONLY, 0L, stream.channel.size())
                    else ByteBuffer.wrap(stream.readBytes())
                }
                FormIndex(data, code == "ru")
            } catch (_: java.io.IOException) {
                // Keep the original dictionary usable with older asset bundles.
                null
            } catch (_: IllegalArgumentException) {
                // An invalid header must not disable the entire keyboard.
                null
            }
        }
    }
}
