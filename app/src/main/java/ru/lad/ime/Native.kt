package ru.lad.ime

import java.util.concurrent.atomic.AtomicLong

/**
 * Call transcribe, generate and unload on a worker. Only cancel is intended for the UI thread.
 * A generation number also invalidates calls which were waiting to acquire the model lock.
 * An empty result is never an instruction to erase text in the editor.
 */
object Native {
    private val lock = Any()
    private val generation = AtomicLong()
    @Volatile private var hasWhisper = false
    @Volatile private var hasLlama = false

    fun transcribe(path: String, samples: FloatArray, lang: String): String {
        if (lang != "ru" && lang != "en" && lang != "auto") return ""
        if (samples.size !in 1600..(16000 * 17)) return ""
        return runModel { id ->
            if (hasLlama) lFree()
            if (!hasWhisper) {
                System.loadLibrary("lad_whisper")
                hasWhisper = true
            }
            if (id == generation.get()) wRun(path, samples, lang, id) else null
        }
    }

    fun generate(path: String, prompt: String, maxTokens: Int, active: () -> Boolean = { true }): String {
        if (prompt.isBlank() || prompt.length > 8192 || maxTokens <= 0) return ""
        return runModel { id ->
            // Cancellation may have raced with this job before runModel read its generation.
            if (!active()) return@runModel null
            if (hasWhisper) wFree()
            if (!hasLlama) {
                System.loadLibrary("lad_llama")
                hasLlama = true
            }
            if (id != generation.get()) return@runModel null
            val bytes = prompt.encodeToByteArray()
            try {
                lRun(path, bytes, maxTokens.coerceAtMost(1024), id)
            } finally {
                bytes.fill(0)
            }
        }
    }

    private fun runModel(operation: (Long) -> ByteArray?): String {
        val id = generation.get()
        return synchronized(lock) {
            if (id != generation.get()) return@synchronized ""
            try {
                val bytes = operation(id) ?: return@synchronized ""
                try {
                    if (id == generation.get()) bytes.decodeToString(throwOnInvalidSequence = true).trim()
                    else ""
                } finally {
                    bytes.fill(0)
                }
            } catch (_: LinkageError) {
                ""
            } catch (_: Exception) {
                ""
            } catch (_: OutOfMemoryError) {
                releaseModels()
                ""
            }
        }
    }

    fun cancel() {
        val next = generation.incrementAndGet()
        if (hasWhisper) wCancel(next)
        if (hasLlama) lCancel(next)
    }

    fun unload() {
        cancel()
        synchronized(lock) { releaseModels() }
    }

    private fun releaseModels() {
        if (hasWhisper) wFree()
        if (hasLlama) lFree()
    }

    // Pass user text as standard UTF-8, not JNI's modified UTF-8 (notably for emoji).
    private external fun wRun(path: String, samples: FloatArray, lang: String, id: Long): ByteArray?
    private external fun wCancel(next: Long)
    private external fun wFree()
    private external fun lRun(path: String, prompt: ByteArray, maxTokens: Int, id: Long): ByteArray?
    private external fun lCancel(next: Long)
    private external fun lFree()
}
