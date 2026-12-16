package ru.lad.ime

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.max

/** Exposes the preferred key and both physical copies on folding keyboards. */
internal class SwipeCenters(
    preferred: Map<Char, Pair<Float, Float>>,
    val left: Map<Char, Pair<Float, Float>>,
    val right: Map<Char, Pair<Float, Float>>
) : Map<Char, Pair<Float, Float>> by preferred

/** Immutable weights. Each PredictTrace supplies its own scratch space. */
internal class SwipeNet(input: InputStream) {
    companion object {
        const val FEATURES = 24
        private const val HIDDEN = 32
    }

    private val mean: FloatArray
    private val inverseStd: FloatArray
    private val weights: FloatArray
    private val bias: FloatArray
    private val output: FloatArray

    init {
        val data = DataInputStream(input.buffered())
        require(data.readInt() == 0x53574e31) // SWN1
        require(data.readInt() == FEATURES && data.readInt() == HIDDEN)
        fun vector(n: Int) = FloatArray(n) { data.readFloat().also { require(it.isFinite()) } }
        mean = vector(FEATURES)
        inverseStd = vector(FEATURES)
        weights = vector(FEATURES * HIDDEN)
        bias = vector(HIDDEN)
        output = vector(HIDDEN)
        require(data.read() == -1 && inverseStd.all { it > 0f })
    }

    /** Logit for a gesture–template pair. Input is normalized in place. */
    fun score(f: FloatArray): Float {
        for (i in 0 until FEATURES) {
            f[i] = ((f[i] - mean[i]) * inverseStd[i]).coerceIn(-6f, 6f)
        }
        var offset = 0
        var result = 0f
        for (i in 0 until HIDDEN) {
            var h = bias[i]
            for (j in 0 until FEATURES) h += weights[offset++] * f[j]
            result += max(0f, h) * output[i]
        }
        return result
    }
}
