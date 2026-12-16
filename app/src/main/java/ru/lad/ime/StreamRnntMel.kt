package ru.lad.ime

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/** GigaAM v4, mono 16 kHz. The caller advances by 160 samples per 320-sample window. */
internal class StreamRnntMel {
    private val cosine = DoubleArray(320) { cos(2 * PI * it / 320) }
    private val sine = DoubleArray(320) { -sin(2 * PI * it / 320) }
    private val hann = DoubleArray(320) { (1 - cosine[it]) / 2 }
    private val real = DoubleArray(320)
    private val imag = DoubleArray(320)
    private val power = DoubleArray(161)
    private val bands = Array(64) { band ->
        // HTK mel scale, no area normalization. Convert the boundaries back to FFT bins.
        fun edge(i: Int) = 700.0 * ((1.0 + 8000.0 / 700.0).pow(i / 65.0) - 1) / 50.0
        val left = edge(band)
        val peak = edge(band + 1)
        val right = edge(band + 2)
        val first = left.toInt() + 1
        val weights = DoubleArray(right.toInt() - first + 1) { index ->
            val bin = first + index
            minOf((bin - left) / (peak - left), (right - bin) / (right - peak))
        }
        Band(first, weights)
    }

    private class Band(val first: Int, val weights: DoubleArray)

    /** Uncentered power spectrum, written as log mel [band, time] with a stride of 64. */
    fun write(pcm: FloatArray, features: FloatArray, frame: Int) {
        // 320 = 5 × 64. Deinterleave five radix-2 transforms in bit-reversed order.
        for (r in 0 until 5) {
            val base = r * 64
            for (j in 0 until 64) {
                val n = (Integer.reverse(j) ushr 26) * 5 + r
                real[base + j] = pcm[n] * hann[n]
                imag[base + j] = 0.0
            }
        }
        var span = 2
        while (span <= 64) {
            val half = span / 2
            for (start in 0 until 320 step span) {
                for (j in 0 until half) {
                    val a = start + j
                    val b = a + half
                    val twiddle = j * (320 / span)
                    val x = real[b] * cosine[twiddle] - imag[b] * sine[twiddle]
                    val y = real[b] * sine[twiddle] + imag[b] * cosine[twiddle]
                    real[b] = real[a] - x
                    imag[b] = imag[a] - y
                    real[a] += x
                    imag[a] += y
                }
            }
            span *= 2
        }
        for (k in power.indices) {
            var x = 0.0
            var y = 0.0
            for (r in 0 until 5) {
                val i = r * 64 + k % 64
                val twiddle = r * k % 320
                x += real[i] * cosine[twiddle] - imag[i] * sine[twiddle]
                y += real[i] * sine[twiddle] + imag[i] * cosine[twiddle]
            }
            power[k] = x * x + y * y
        }
        for (i in bands.indices) {
            val band = bands[i]
            var sum = 0.0
            for (j in band.weights.indices) sum += power[band.first + j] * band.weights[j]
            features[i * 64 + frame] = ln(sum.coerceIn(1e-9, 1e9)).toFloat()
        }
    }

    fun clear() {
        real.fill(0.0)
        imag.fill(0.0)
        power.fill(0.0)
    }
}
