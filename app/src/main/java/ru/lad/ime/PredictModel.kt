package ru.lad.ime

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.ln

/** Packed, sorted suffix keys. Lookup touches at most 32 + 12 + 8 continuations. */
private class Continuations(stream: DataInputStream, limit: Int) {
    private val rows = stream.readInt().also { require(it in 0..2_000_000) }
    private val size = stream.readInt().also { require(it in 0..4_000_000) }
    private val keys = LongArray(rows)
    private val offsets = IntArray(rows + 1)
    private val pairs: ByteBuffer

    init {
        val index = ByteBuffer.wrap(ByteArray(rows * 9).also(stream::readFully))
        for (i in keys.indices) {
            keys[i] = index.long
            offsets[i + 1] = offsets[i] + index.get().toInt().also { require(it in 1..limit) }
        }
        require(offsets.last() == size)
        // Decode only the selected entries, avoiding a full pass and
        // millions of exponentials at keyboard startup.
        pairs = ByteBuffer.wrap(ByteArray(size * 4).also(stream::readFully))
    }

    fun target(i: Int) = pairs.getChar(i * 4).code
    fun weight(i: Int) = exp(pairs.getShort(i * 4 + 2) / 1024f)

    fun find(key: Long): IntRange {
        val i = keys.binarySearch(key)
        return if (i >= 0) offsets[i] until offsets[i + 1] else IntRange.EMPTY
    }
}

/**
 * LAD1 is an on-device two-token language model. Position-specific INT8
 * embeddings are added, clamped to [0,127], then projected onto the output
 * vocabulary using a signed INT8 matrix and 32-bit accumulators. The optional
 * CTX1 extension mixes the logits and bigram prior with sparse suffix counts
 * for up to three words, including a distinct sentence-start marker.
 * Mutable inference data are per-request, never retained between editor fields.
 */
internal class PredictModel(input: InputStream) {
    private val words: Array<String>
    private val ids: Map<String, Int>
    private val dimensions: Int
    private val scale: Float
    private val previous: ByteArray
    private val last: ByteArray
    private val output: ByteArray
    private val biases: FloatArray
    private val frequencies: FloatArray
    private val next: Array<IntArray>
    private val strength: Array<FloatArray>
    private val inputs: Int
    private val priors: FloatArray
    private val suffixes: List<Continuations>

    init {
        DataInputStream(input.buffered()).use { stream ->
            require(stream.readInt() == 0x4c414431)
            val size = stream.readInt().also { require(it in 1..16384) }
            val targets = stream.readInt().also { require(it in 1..size) }
            dimensions = stream.readInt().also { require(it in 1..256) }
            scale = stream.readFloat()
            inputs = size
            val neural = Array(size) { stream.readUTF() }
            previous = ByteArray((size + 1) * dimensions).also { stream.readFully(it) }
            last = ByteArray(previous.size).also { stream.readFully(it) }
            output = ByteArray(targets * dimensions).also { stream.readFully(it) }
            biases = FloatArray(targets) { stream.readFloat() }
            frequencies = FloatArray(targets) { stream.readFloat() }
            next = Array(size + 1) { IntArray(0) }
            strength = Array(size + 1) { FloatArray(0) }
            for (i in next.indices) {
                val count = stream.readUnsignedByte()
                val indices = IntArray(count)
                val weights = FloatArray(count)
                for (j in indices.indices) {
                    indices[j] = stream.readUnsignedShort().also { require(it < targets) }
                    weights[j] = ln(1f + stream.readInt())
                }
                next[i] = indices
                strength[i] = weights
            }
            val marker = stream.read()
            if (marker < 0) {
                words = neural
                priors = FloatArray(0)
                suffixes = emptyList()
            } else {
                require(marker == 0x43 && stream.readUnsignedByte() == 0x54 &&
                    stream.readUnsignedShort() == 0x5831) // CTX1
                val n = stream.readInt().also { require(it in size..65534) }
                words = Array(n) { if (it < size) neural[it] else stream.readUTF() }
                priors = FloatArray(n) { stream.readFloat() }
                suffixes = listOf(32, 12, 8).map { Continuations(stream, it) }
                require(stream.read() == -1)
            }
            ids = HashMap<String, Int>(words.size * 4 / 3 + 1).apply {
                for (i in words.indices) put(words[i], i)
                for (i in words.indices) if ('ё' in words[i]) putIfAbsent(words[i].replace('ё', 'е'), i)
            }
        }
    }

    enum class Variant { FREQUENCY, BIGRAM, INT8, COMBINED }

    inner class Context(
        private val scores: FloatArray, private val variant: Variant,
        private val extraIds: IntArray? = null, private val extraScores: FloatArray? = null,
        private val normalizer: Float = Float.NaN
    ) {
        // A rare continuation can have a large relative lift even if the
        // model assigns it little probability. For partial or ambiguous
        // input, also reward likely continuations of the actual sentence.
        fun relevance(word: String): Float = evidence(word, true)
        fun lift(word: String): Float = evidence(word, false)

        private fun evidence(word: String, calibrated: Boolean): Float {
            val id = ids[word] ?: return 0f
            if (!normalizer.isNaN()) {
                val score = if (id < scores.size) scores[id] else {
                    val slot = extraIds!!.indexOf(id)
                    if (slot < 0) return 0f
                    extraScores!![slot]
                }
                val logP = score - normalizer
                val lift = (logP - priors[id]).coerceIn(-3f, 4f)
                if (!calibrated) return lift
                return .55f * lift + .72f * (logP + 6f).coerceAtLeast(0f)
            }
            if (id >= scores.size) return 0f
            val evidence = when (variant) {
                Variant.FREQUENCY -> 0f
                Variant.BIGRAM -> .55f * (scores[id] - .10f * frequencies[id])
                Variant.INT8 -> .83f * (scores[id] - frequencies[id])
                Variant.COMBINED -> scores[id] - .83f * frequencies[id]
            }
            return evidence.coerceIn(-3f, 4f)
        }

        fun best(extra: (String) -> Float = { 0f }): List<String> {
            val top = IntArray(3) { -1 }
            val values = FloatArray(3) { Float.NEGATIVE_INFINITY }
            for (slot in 0 until scores.size + (extraIds?.size ?: 0)) {
                val id = if (slot < scores.size) slot else extraIds!![slot - scores.size]
                val score = if (slot < scores.size) scores[slot] else extraScores!![slot - scores.size]
                val value = score + extra(words[id])
                if (value <= values[2]) continue
                var j = 2
                while (j > 0 && value > values[j - 1]) {
                    values[j] = values[j - 1]
                    top[j] = top[j - 1]
                    j--
                }
                values[j] = value
                top[j] = id
            }
            return top.filter { it >= 0 }.map { words[it] }
        }
    }

    fun infer(context: String, variant: Variant = Variant.COMBINED): Context {
        val window = context.takeLast(1024)
        val start = window.indexOfLast { it == '\n' || it == '!' || it == '?' || it == '.' } + 1
        val tokens = TOKEN.findAll(window.substring(start).lowercase().replace('’', '\''))
            .map { it.value }.toList().takeLast(3)
        val firstId = (ids[tokens.getOrNull(tokens.size - 2)] ?: inputs).coerceAtMost(inputs)
        val lastId = (ids[tokens.lastOrNull()] ?: inputs).coerceAtMost(inputs)
        if (variant == Variant.FREQUENCY) return Context(frequencies, variant)
        val scores = FloatArray(biases.size)
        if (variant == Variant.BIGRAM) {
            for (id in scores.indices) scores[id] = .10f * frequencies[id]
        } else {
            val hidden = ByteArray(dimensions)
            for (k in hidden.indices) {
                val sum = previous[firstId * dimensions + k] + last[lastId * dimensions + k]
                hidden[k] = sum.coerceIn(0, 127).toByte()
            }
            var offset = 0
            for (id in scores.indices) {
                var dot = 0
                for (k in hidden.indices) dot += hidden[k] * output[offset++]
                val raw = dot * scale + biases[id]
                scores[id] = if (variant == Variant.INT8) raw else .83f * raw
            }
        }
        if (variant != Variant.INT8) {
            val coefficient = if (variant == Variant.BIGRAM) 1f else .55f
            for (n in next[lastId].indices)
                scores[next[lastId][n]] += coefficient * strength[lastId][n]
        }
        if (variant != Variant.COMBINED || suffixes.isEmpty()) return Context(scores, variant)
        // Add each sparse distribution to the normalized prediction of the
        // previous level. Track its mass separately to avoid a dense pass
        // over the extended vocabulary at every keystroke.
        var key = 0L
        var mass = 0f
        var count = 0
        val extraIds = IntArray(55)
        val extraScores = FloatArray(55)
        fun add(id: Int, delta: Float) {
            if (id < scores.size) {
                scores[id] = ln(exp(scores[id]) + delta)
            } else {
                var slot = 0
                while (slot < count && extraIds[slot] != id) slot++
                if (slot == count) {
                    extraIds[count++] = id
                    extraScores[slot] = ln(delta)
                } else {
                    extraScores[slot] = ln(exp(extraScores[slot]) + delta)
                }
            }
        }
        for (depth in suffixes.indices) {
            val idPlusOne = if (depth == tokens.size && depth > 0) 65535L
                else (ids[tokens.getOrNull(tokens.lastIndex - depth)] ?: break) + 1L
            key = key or (idPlusOne shl (depth * 16))
            val table = suffixes[depth]
            val range = table.find(key)
            if (range.isEmpty()) continue
            if (mass == 0f) for (s in scores) mass += exp(s)
            var added = 0f
            for (j in range) {
                val id = table.target(j)
                if (id !in words.indices) continue
                val delta = table.weight(j) * mass
                added += delta
                add(id, delta)
            }
            mass += added
        }
        // In the parallel corpus greetings are disproportionately addressed to
        // named example characters. Mix in ordinary chat openings at BOS only.
        val greeting = if (tokens.size == 1) GREETINGS[tokens[0]] else null
        if (greeting != null) {
            if (mass == 0f) for (s in scores) mass += exp(s)
            val base = mass
            for ((rank, word) in greeting.withIndex()) {
                val id = ids[word] ?: continue
                val bonus = base * (1.2f - .27f * rank)
                add(id, bonus)
                mass += bonus
            }
        }
        return if (mass == 0f) Context(scores, variant) else
            Context(scores, variant, extraIds.copyOf(count), extraScores.copyOf(count), ln(mass))
    }

    private companion object {
        val GREETINGS = mapOf(
            "привет" to listOf("как", "ты", "что"),
            "приветик" to listOf("как", "ты", "что"),
            "здравствуй" to listOf("как", "ты", "я"),
            "здравствуйте" to listOf("подскажите", "можно", "я"),
            "приветствую" to listOf("вас", "как", "подскажите"),
            "hi" to listOf("how", "there", "can"),
            "hello" to listOf("how", "there", "everyone"),
            "hey" to listOf("how", "are", "can")
        )
        val TOKEN = Regex("[a-zа-яё]+(?:['-][a-zа-яё]+)*")
    }
}

