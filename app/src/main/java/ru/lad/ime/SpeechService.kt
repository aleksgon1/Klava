package ru.lad.ime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val BLOCK = 8192

/** Local-only IPC. A native failure here cannot take the editor or the IME down with it. */
class SpeechService : Service() {
    private var model = ""
    private var live: StreamRnnt? = null
    private var phrase: FloatArray? = null
    private var count = 0

    private val decoder = object : IVoiceDecoder.Stub() {
        private inline fun <T> checked(action: () -> T): T {
            check(Binder.getCallingUid() == Process.myUid())
            return try { action() }
            catch (_: Exception) { throw IllegalStateException("Speech decoder") }
            catch (_: LinkageError) { throw IllegalStateException("Speech library") }
            catch (_: OutOfMemoryError) { throw IllegalStateException("Speech memory") }
        }

        @Synchronized override fun open(engine: String, raw: Boolean) = checked {
            dispose()
            when (engine) {
                "stream" -> live = StreamRnnt(applicationContext, raw)
                "giga", "whisper" -> {
                    check(Models.ready(engine))
                    phrase = FloatArray(SpeechSegments.RATE * 15)
                    // Whisper's JNI opens weights only with a real utterance. Never fake speech.
                    if (engine == "giga") Engines.loadGiga()
                }
                else -> error("Unknown speech model")
            }
            model = engine
        }

        @Synchronized override fun feed(pcm: FloatArray): String = checked {
            try {
                require(pcm.size in 1..BLOCK)
                live?.accept(pcm) ?: run {
                    val buffer = checkNotNull(phrase)
                    require(count + pcm.size <= buffer.size)
                    pcm.copyInto(buffer, count)
                    count += pcm.size
                    ""
                }
            } finally { pcm.fill(0f) }
        }

        @Synchronized override fun finish(lang: String): String = checked {
            live?.finish() ?: run {
                val clip = checkNotNull(phrase).copyOf(count)
                try { Engines.transcribe(clip, model, lang) } finally {
                    clip.fill(0f)
                    clearPhrase()
                }
            }
        }

        @Synchronized override fun reset() = checked {
            live?.reset()
            clearPhrase()
        }

        // Whisper may be busy in finish(). Cancellation must not wait behind inference.
        override fun cancel() = checked { Native.cancel() }

        @Synchronized override fun release() = checked { dispose() }
    }

    private fun clearPhrase() {
        phrase?.fill(0f, 0, count)
        count = 0
    }
    private fun dispose() {
        clearPhrase()
        phrase = null
        val active = live
        live = null
        if (model == "giga" || model == "whisper") Engines.unload()
        model = ""
        active?.close()
    }
    override fun onBind(intent: Intent): IBinder = decoder
    override fun onDestroy() {
        synchronized(decoder) { runCatching { dispose() } }
        super.onDestroy()
    }
}

/** Called exclusively on Engines.worker. Never block Android's main thread on binding or inference. */
internal class SpeechLink(context: Context, val model: String, val raw: Boolean) : AutoCloseable {
    private val app = context.applicationContext
    private val ready = CountDownLatch(1)
    @Volatile private var binder: IBinder? = null
    private val remote: IVoiceDecoder
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            binder = service
            ready.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) { ready.countDown() }
        override fun onNullBinding(name: ComponentName) { ready.countDown() }
        override fun onBindingDied(name: ComponentName) { ready.countDown() }
    }

    init {
        check(Looper.myLooper() != Looper.getMainLooper())
        try {
            bound = app.bindService(Intent(app, SpeechService::class.java), connection, Context.BIND_AUTO_CREATE)
            check(bound && ready.await(7, TimeUnit.SECONDS))
            remote = IVoiceDecoder.Stub.asInterface(checkNotNull(binder))
            remote.open(model, raw)
        } catch (t: Throwable) {
            unbind()
            throw t
        }
    }

    val alive: Boolean get() = bound && remote.asBinder().isBinderAlive
    fun accept(samples: FloatArray): String {
        if (samples.size <= BLOCK) return remote.feed(samples)
        // Keep every transaction <=32 KiB, including a 15 s fallback after process death.
        var result = ""
        for (i in samples.indices step BLOCK) {
            val chunk = samples.copyOfRange(i, minOf(i + BLOCK, samples.size))
            try { result = remote.feed(chunk) } finally { chunk.fill(0f) }
        }
        return result
    }
    fun finish(lang: String = "auto"): String = remote.finish(lang)
    fun reset() = remote.reset()
    fun cancel() { runCatching { remote.cancel() } }
    private fun unbind() {
        if (!bound) return
        bound = false
        runCatching { app.unbindService(connection) }
    }
    override fun close() {
        if (!bound) return
        try { runCatching { remote.release() } } finally { unbind() }
    }
}
