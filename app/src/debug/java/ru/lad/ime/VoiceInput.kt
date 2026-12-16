package ru.lad.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Debug-only input switch. The instrumentation and the IME share the main thread. */
class VoiceInput(
    context: Context, partial: (FloatArray) -> Unit, final: (FloatArray, Boolean) -> Unit,
    private val done: () -> Unit, error: (String) -> Unit
) {
    internal class Fixture(val samples: ShortArray) {
        var started = false
        var delivered = 0
        var finished = false
    }

    internal companion object {
        var testAudio: Fixture? = null
    }

    // Bind once. A stopped, exhausted or cleared fixture cannot fall through to Capture.
    private val fixture = testAudio
    private val capture = if (fixture == null) Capture(context, partial, final, done, error) else null
    private val segments = fixture?.let { SpeechSegments(partial, final) }
    private val main = Handler(Looper.getMainLooper())
    private var startedAt = 0L
    private var running = false
    private val frame = object : Runnable {
        override fun run() {
            val source = fixture ?: return
            if (!running || source !== testAudio) return
            val end = minOf(source.delivered + SpeechSegments.FRAME, source.samples.size)
            checkNotNull(segments).accept(source.samples.copyOfRange(source.delivered, end))
            source.delivered = end
            // Stay open at EOF until the real Done button is pressed.
            if (running && end < source.samples.size) {
                main.postAtTime(this, startedAt + end * 1000L / SpeechSegments.RATE + 20)
            }
        }
    }

    fun start() {
        if (capture != null) return capture.start()
        val source = checkNotNull(fixture)
        check(!source.started && source === testAudio && source.samples.isNotEmpty())
        source.started = true
        running = true
        startedAt = SystemClock.uptimeMillis()
        main.postAtTime(frame, startedAt + 20)
    }

    fun cancel() {
        if (capture != null) return capture.cancel()
        running = false
        main.removeCallbacks(frame)
        segments?.clear()
    }

    fun finish() {
        if (capture != null) return capture.finish()
        if (!running) return
        running = false
        main.removeCallbacks(frame)
        checkNotNull(segments).finish()
        checkNotNull(fixture).finished = true
        done()
    }
}
