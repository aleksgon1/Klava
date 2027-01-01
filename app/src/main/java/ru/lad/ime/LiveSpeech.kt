package ru.lad.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicInteger

/**
 * A single press of the microphone. Audio and the terminal barrier share the same FIFO.
 * Inputs are owned by this object. Call controls on main. All native state stays on worker.
 */
internal class LiveSpeech(
    context: Context, private val streaming: Boolean, private val raw: Boolean,
    private val fallback: String?, private val lang: String,
    private val onText: (String, Boolean, Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onDone: () -> Unit,
    private val onFallback: () -> Unit = {}
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Engines.worker
    private val queued = AtomicInteger()
    @Volatile private var closed = false
    private var ending = false
    private val app = context.applicationContext
    private var stream: SpeechLink? = null
    @Volatile private var batch: SpeechLink? = null
    private var sent = 0
    private var previous = ""
    private var overlap = false
    private var failed = false

    init {
        worker.execute {
            if (!closed && streaming) attempt {
                stream = Engines.openSpeech(app, "stream", raw)
            }
        }
    }

    fun partial(samples: FloatArray) = enqueue(samples, false, false)
    fun complete(samples: FloatArray, overlap: Boolean) = enqueue(samples, true, overlap)

    private fun enqueue(samples: FloatArray, final: Boolean, seam: Boolean) {
        if (closed || ending || (!streaming && !final)) {
            samples.fill(0f)
            return
        }
        if (queued.addAndGet(samples.size) > SpeechSegments.RATE * 40) {
            samples.fill(0f)
            queued.addAndGet(-samples.size)
            close()
            onError("Распознавание отстаёт. Повторите последнюю фразу")
            return
        }
        worker.execute {
            try {
                if (!closed && !failed) consume(samples, final, seam)
            } finally {
                samples.fill(0f)
                queued.addAndGet(-samples.size)
            }
        }
    }

    private fun consume(samples: FloatArray, final: Boolean, seam: Boolean) {
        val live = stream
        if (!final) {
            if (live != null) attempt {
                val text = live.accept(samples)
                sent += samples.size
                if (text != previous) {
                    previous = text
                    publish(text, false, overlap)
                }
            }
            return
        }
        // The final clip includes prefix, 160 ms increments, and the tail up to pause/Stop.
        // Decode only the unseen tail. Retain the full clip for legacy engines or recovery.
        var result: String? = null
        if (live != null) attempt {
            check(sent <= samples.size)
            if (sent < samples.size) {
                val tail = samples.copyOfRange(sent, samples.size)
                try { live.accept(tail) } finally { tail.fill(0f) }
            }
            result = live.finish()
            live.reset()
        }
        if (closed || failed) return
        val text = result ?: recognizePhrase(samples) ?: return
        publish(text, true, seam)
        sent = 0
        previous = ""
        overlap = samples.size == SpeechSegments.RATE * 15
    }

    private fun recognizePhrase(samples: FloatArray): String? {
        return try {
            val decoder = batch ?: Engines.openSpeech(app, checkNotNull(fallback)).also { batch = it }
            if (closed) return null
            decoder.accept(samples)
            if (closed) null else decoder.finish(lang)
        } catch (_: Exception) {
            failed = true
            release(reuse = false)
            main.post { if (!closed) onError("Речевая модель недоступна. Выберите другую в настройках диктовки") }
            null
        }
    }

    private fun publish(text: String, final: Boolean, seam: Boolean) {
        main.post { if (!closed) onText(text, final, seam) }
    }

    private inline fun attempt(operation: () -> Unit) {
        try { operation() }
        catch (_: Exception) { recover() }
        catch (_: LinkageError) { recover() }
        catch (_: OutOfMemoryError) { recover() }
    }

    private fun recover() {
        release(reuse = false)
        if (fallback != null) {
            main.post { if (!closed) onFallback() }
        } else {
            failed = true
            main.post { if (!closed) onError("Не удалось запустить GigaAM v4. Проверьте память или выберите другую модель") }
        }
    }

    fun finish() {
        if (closed || ending) return
        ending = true
        worker.execute {
            release(reuse = !failed)
            main.post { if (!closed && !failed) onDone() }
        }
    }

    private fun release(reuse: Boolean) {
        val model = batch ?: stream
        batch = null
        stream = null
        previous = ""
        if (model != null) Engines.releaseSpeech(model, reuse)
    }

    override fun close() {
        if (closed) return
        closed = true
        batch?.cancel()
        worker.execute { release(reuse = !failed) }
    }
}
