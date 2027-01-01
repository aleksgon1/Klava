package ru.lad.ime

import android.content.Context
import java.util.concurrent.Executors

/** One set of editor weights per visible keyboard. No typed text is used to warm it. */
internal class WarmEditor(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    val worker = Executors.newSingleThreadExecutor()
    @Volatile private var model: DictationEditor? = null
    @Volatile private var closed = false
    @Volatile var ready = false
        private set

    init {
        worker.execute {
            ready = runCatching {
                val engine = DictationEditor(app)
                model = engine
                !closed && engine.warmup() && !closed
            }.getOrDefault(false)
        }
    }

    /** Run on worker, behind the warm-up. */
    fun generate(prompt: String, limit: Int): String =
        if (!closed && ready) model?.generate(prompt, limit).orEmpty() else ""

    fun interrupt() {
        if (ready) model?.interrupt()
    }

    override fun close() {
        if (closed) return
        closed = true
        model?.cancel()
        worker.execute { model?.close() }
        worker.shutdown()
    }
}
