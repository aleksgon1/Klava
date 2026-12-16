package ru.lad.ime

import kotlin.math.sqrt

/** A bounded 16 kHz ring. VAD decisions use 20 ms frames regardless of read boundaries. */
internal class SpeechSegments(
    private val partial: (FloatArray) -> Unit,
    private val complete: (FloatArray, Boolean) -> Unit
) {
    companion object {
        const val RATE = 16_000
        const val FRAME = RATE / 50
        private const val LIMIT = 15 * RATE
        private const val HOLD = 30 // 600 ms
        private const val STRIDE = 8 // 160 ms, new samples only
        private const val PREROLL = 10 * FRAME
        private const val OVERLAP = 15 * FRAME
    }

    private val ring = FloatArray(LIMIT)
    private var write = 0
    private var size = 0
    private var frameSize = 0
    private var power = 0.0
    private var noise = 0.0018
    private var talking = false
    private var voiced = 0
    private var pause = 0
    private var elapsed = 0
    private var sent = 0
    private var overlap = false

    fun accept(data: ShortArray, count: Int = data.size) {
        require(count in 0..data.size)
        for (i in 0 until count) append(data[i] / 32768f)
    }

    private fun append(value: Float) {
        ring[write] = value
        if (++write == LIMIT) write = 0
        size++
        power += value * value
        if (++frameSize != FRAME) return
        val level = sqrt(power / FRAME)
        frameSize = 0
        power = 0.0
        val loud = level >= maxOf(0.0045, noise * 3.0)
        if (!talking) {
            size = minOf(size, PREROLL)
            if (!loud) {
                noise = (noise * 0.965 + level * 0.035).coerceIn(0.0005, 0.01)
                voiced = 0
                return
            }
            // Reject isolated clicks but retain the attack and a little leading context.
            if (++voiced < 3) return
            talking = true
            elapsed = voiced
        } else {
            ++elapsed
            if (loud) {
                voiced++
                pause = 0
            } else pause++
        }

        when {
            pause >= HOLD -> {
                emit()
                resetSegment()
            }
            size >= LIMIT -> {
                emit()
                // Retain only the tail. Never emit a new segment consisting of that tail alone.
                size = OVERLAP
                sent = 0
                elapsed = 0
                voiced = 0
                overlap = true
            }
            elapsed >= STRIDE -> {
                if (voiced > 0) {
                    partial(snapshot(sent))
                    sent = size
                }
                elapsed = 0
            }
        }
    }

    private fun emit() {
        if (talking && voiced > 0) complete(snapshot(), overlap)
    }

    private fun snapshot(skip: Int = 0): FloatArray {
        val count = size - skip
        val result = FloatArray(maxOf(count, RATE / 10))
        val start = (write - count + LIMIT) % LIMIT
        val first = minOf(count, LIMIT - start)
        ring.copyInto(result, 0, start, start + first)
        if (first < count) ring.copyInto(result, first, 0, count - first)
        return result
    }

    private fun resetSegment() {
        size = 0
        sent = 0
        talking = false
        voiced = 0
        pause = 0
        elapsed = 0
        overlap = false
    }

    fun finish() {
        while (frameSize != 0) append(0f)
        emit()
        clear()
    }

    fun clear() {
        ring.fill(0f)
        write = 0
        frameSize = 0
        power = 0.0
        noise = 0.0018
        resetSegment()
    }
}
