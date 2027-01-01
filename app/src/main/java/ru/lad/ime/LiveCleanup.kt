package ru.lad.ime

import android.os.Handler
import android.os.Looper

/** Owned by one microphone session. All callbacks and draft changes are on the main thread. */
internal class LiveCleanup(
    private val editor: WarmEditor, spaces: Boolean,
    private val onText: (String, Boolean) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onDone: () -> Unit,
    private val onApproved: ((String, List<Repair>) -> Unit)? = null
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = editor.worker
    private val buffer = SentenceBuffer(spaces, onApproved != null)
    @Volatile private var closed = false
    private var started = false
    private var busy = false
    private var ending = false
    private var fallback = false
    private val deadline = Runnable {
        if (!closed) {
            fallback = true
            pump()
        }
    }

    fun start() {
        if (closed || started) return
        started = true
        busy = true
        onStatus("Загружаю Qwen…")
        worker.execute {
            val ok = editor.ready
            main.post {
                if (!closed) {
                    busy = false
                    fallback = !ok
                    if (!ending) onStatus(if (ok) "Qwen готов" else "Обычная очистка")
                    pump()
                }
            }
        }
    }

    fun input(part: String, confirmed: Boolean) {
        if (closed || ending) return
        if (part.isNotBlank()) start()
        buffer.input(part, confirmed)
        pump()
    }

    fun finish() {
        if (closed || ending) return
        ending = true
        onStatus("Завершаю правку…")
        main.postDelayed(deadline, 15_000)
        pump()
    }

    private fun pump() {
        val step = buffer.step(ending, fallback)
        if (step.commit.isNotEmpty()) {
            if (onApproved != null) onApproved(step.commit, step.changes) else onText(step.commit, true)
        }
        if (closed) return
        if (ending && step.request == null) {
            onDone()
            return
        }
        if (step.preview.isNotEmpty() || step.commit.isEmpty()) onText(step.preview, false)
        val source = step.request ?: return
        if (closed || busy || fallback) return
        busy = true
        worker.execute {
            if (closed) return@execute
            val approved = mutableListOf<Repair>()
            val result = runCatching {
                Concise.revise(source, if (onApproved != null) approved else null, editor::generate)
            }.getOrElse { approved.clear(); Fillers.clean(source) }
            main.post {
                if (!closed) {
                    busy = false
                    buffer.answer(source, result, approved)
                    pump()
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(deadline)
        if (busy) editor.interrupt()
    }
}
