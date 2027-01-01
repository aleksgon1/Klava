package ru.lad.ime

import kotlin.math.hypot

internal data class SwipePart(val path: List<TracePoint>, val centers: Map<Char, Pair<Float, Float>>)

/** A letter-to-space-to-letter excursion is a separator only in the middle of the space bar. */
internal object KeysFlow {
    fun split(points: List<TracePoint>, zones: List<Zone>, unit: Float): List<List<TracePoint>> {
        if (points.size < 3 || unit <= 0f) return listOf(points)
        val spaces = zones.filter { it.key.value == ":space" }
        val letters = zones.filter { it.key.letter }
        fun space(p: TracePoint) = spaces.any {
            it.contains(p.x * unit, p.y * unit) && p.y * unit >= it.top + .28f * it.height
        }
        fun letter(p: TracePoint) = letters.any { it.contains(p.x * unit, p.y * unit) }
        val cuts = ArrayList<IntRange>()
        var start = 0
        var separated = false
        for (i in points.indices) {
            if (space(points[i])) {
                if (!separated) {
                    var end = i-1
                    while (end >= start && !letter(points[end])) end--
                    if (end >= start) cuts += start..end
                }
                separated = true
            } else if (separated && letter(points[i])) {
                start = i
                separated = false
            }
        }
        if (cuts.isEmpty()) return listOf(points)
        if (!separated) cuts += start..points.lastIndex
        // Crossing several rows on the way to Space must not add a phantom letter.
        // Look for a turn or a brief pause near the first/last key of each part.
        return cuts.map { range ->
            val lo = if (range.first == 0) 0 else edge(points, range.first, range.last, 1)
            val hi = if (range.last == points.lastIndex) range.last else edge(points, range.last, range.first, -1)
            if (lo <= hi) points.subList(lo, hi + 1) else points.subList(range.first, range.last + 1)
        }
    }

    private fun edge(points: List<TracePoint>, from: Int, to: Int, step: Int): Int {
        if (from == to || kotlin.math.abs(points[from].time - points[from-step].time) > 36 ||
            hypot(points[from].x-points[from-step].x, points[from].y-points[from-step].y) > .8f) return from
        var i = from
        fun distance(a: TracePoint, b: TracePoint) = hypot(a.x - b.x, a.y - b.y)
        while (i != to) {
            val p = points[i]
            if (distance(p, points[from]) > 4.8f) break
            var a = i - step
            var b = i + step
            while (a-step in points.indices && distance(points[a], p) < .32f) a -= step
            while (b != to && distance(points[b], p) < .32f) b += step
            val d1 = distance(p, points[a])
            val d2 = distance(p, points[b])
            // A last key directly above Space may have no visible turn. A change
            // in movement speed still separates the two legs of the gesture.
            if (i-2*step in points.indices && (to-i)*step >= 2) {
                val before = points[i-2*step]
                val after = points[i+2*step]
                val incoming = distance(before,p) / kotlin.math.abs(p.time-before.time).coerceAtLeast(1)
                val outgoing = distance(after,p) / kotlin.math.abs(after.time-p.time).coerceAtLeast(1)
                if (incoming > 0f && outgoing > 0f &&
                    maxOf(incoming,outgoing) > minOf(incoming,outgoing)*1.40f) return i
            }
            val dot = (p.x - points[a].x) * (points[b].x - p.x) + (p.y - points[a].y) * (points[b].y - p.y)
            if ((d1 > .15f && d2 > .15f && dot < .70f * d1 * d2) ||
                kotlin.math.abs(points[b].time - points[a].time) >= 90 && d1 + d2 < 1.4f) return i
            i += step
        }
        return from
    }
}

/** No raw coordinates or words are saved. A repeated backspace-and-retap at a
 * shared edge adapts that edge only. Retapping the original letter reverses it. */
internal class TapBias {
    private data class Hit(val layout: String, val raw: Char, val typed: Char, val other: Char, val at: Long)
    private var last: Hit? = null
    private var deleted: Hit? = null
    private var loaded = ""
    private val counts = mutableMapOf<String, Int>()

    fun reset() { last = null; deleted = null }
    fun load(value: String) {
        if (loaded == value) return
        loaded = value
        counts.clear()
        value.split(',').forEach { part ->
            val count = part.substringAfter('=').toIntOrNull() ?: return@forEach
            if (count in 1..7) counts[part.substringBefore('=')] = count
        }
    }

    fun tap(zones: List<Zone>, index: Int, x: Float, layout: String, now: Long,
            normal: String, save: (String) -> Unit): String {
        val zone = zones[index]
        if (zone.key.value == ":del") {
            deleted = last?.takeIf { now-it.at in 0..1300 }
            last = null
            return normal
        }
        val previous = deleted
        reset()
        if (!zone.key.letter) return normal
        val raw = zone.key.value.single().lowercaseChar()
        if (previous != null && previous.layout == layout && now - previous.at in 0..2600 &&
            raw != previous.typed && (raw == previous.other || raw == previous.raw)) {
            val key = "$layout:" + previous.raw + previous.other
            val n = ((counts[key] ?: 0) + if (raw == previous.raw) -2 else 1).coerceIn(0, 7)
            if (n == 0) counts.remove(key) else counts[key] = n
            loaded = counts.entries.joinToString(",") { it.key + "=" + it.value }
            save(loaded)
        }
        val side = if (x < zone.x) -1 else 1
        val adjacent = zones.getOrNull(index + side) ?: return normal
        if (!adjacent.key.letter || adjacent.top != zone.top) return normal
        val edge = if (side < 0) zone.left else zone.right
        if (edge != (if (side < 0) adjacent.right else adjacent.left)) return normal
        val fraction = kotlin.math.abs(edge - x) / minOf(zone.width, adjacent.width)
        if (fraction > .21f) return normal
        val other = adjacent.key.value.single().lowercaseChar()
        val count = counts["$layout:$raw$other"] ?: 0
        val result = if (count >= 3 && fraction <= (.07f + .02f * count)) adjacent.key.value else normal
        last = Hit(layout, raw, result.single().lowercaseChar(), other, now)
        return result
    }
}
