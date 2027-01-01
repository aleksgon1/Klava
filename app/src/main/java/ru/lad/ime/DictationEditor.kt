package ru.lad.ime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs in :dictation_editor. No native state is shared with speech or manual revision. */
class DictationEditorService : Service() {
    companion object {
        // Keep unload ordered before any new load, even across a rapid unbind/rebind.
        private val worker = Executors.newSingleThreadExecutor { task ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            }, "Qwen-dictation")
        }
        private const val PROBE = "<|im_start|>user\nOK /no_think<|im_end|>\n<|im_start|>assistant\n"
    }

    @Volatile private var owner: IBinder? = null
    private var destroyed = false

    private fun release() {
        if (owner == null) return
        owner = null
        Native.cancel()
        worker.execute { Native.unload() }
    }

    private val endpoint = object : IDictationEditor.Stub() {
        @Synchronized override fun warmup(session: IBinder, reply: ResultReceiver) {
            if (Binder.getCallingUid() != Process.myUid() || destroyed) return
            release()
            owner = session
            submit(session, PROBE, 1, reply)
        }

        @Synchronized override fun generate(session: IBinder, prompt: String, maxTokens: Int, reply: ResultReceiver) {
            if (Binder.getCallingUid() != Process.myUid() || destroyed) return
            submit(session, prompt, maxTokens, reply)
        }

        @Synchronized override fun interrupt(session: IBinder) {
            if (Binder.getCallingUid() == Process.myUid() && owner == session) Native.cancel()
        }

        @Synchronized override fun cancel(session: IBinder) {
            if (Binder.getCallingUid() == Process.myUid() && owner == session) release()
        }
    }

    private fun submit(session: IBinder, prompt: String, limit: Int, reply: ResultReceiver) {
        worker.execute {
            val result = runCatching {
                if (owner != session || !Models.ready("qwen")) return@runCatching null
                Native.generate(Models.get("qwen").path.absolutePath, prompt, limit) { owner == session }
            }.getOrNull()
            // The one-token probe fills the mmap and deliberately has no output. JNI
            // only returns text after EOS. Never expose the probe as a correction.
            if (result == null || owner != session) reply.send(0, null)
            else reply.send(1, Bundle().apply { putString("text", result) })
        }
    }

    override fun onBind(intent: Intent): IBinder = endpoint

    override fun onDestroy() {
        synchronized(endpoint) {
            destroyed = true
            release()
        }
        super.onDestroy()
    }
}

/** One visible keyboard. Only interruption and cancellation run on the UI thread. */
internal class DictationEditor(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val session = Binder()
    private val connected = CountDownLatch(1)
    private var bound = false
    private var warmed = false
    @Volatile private var remote: IDictationEditor? = null
    @Volatile private var cancelled = false
    @Volatile private var pending: Reply? = null

    private class Reply : ResultReceiver(null) {
        val done = CountDownLatch(1)
        var value: String? = null
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            if (resultCode == 1) value = resultData?.getString("text")
            done.countDown()
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (!cancelled) remote = IDictationEditor.Stub.asInterface(service)
            connected.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) = cancel()
        override fun onBindingDied(name: ComponentName) = cancel()
        override fun onNullBinding(name: ComponentName) = cancel()
    }

    fun warmup(): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (cancelled || !Models.ready("qwen")) return false
        if (bound) return warmed
        bound = runCatching {
            app.bindService(Intent(app, DictationEditorService::class.java), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound || !await(connected, 7)) return false
        warmed = request { editor, reply -> editor.warmup(session, reply) } != null
        return warmed
    }

    fun generate(prompt: String, maxTokens: Int): String {
        if (!warmed || cancelled || prompt.isBlank() || prompt.length > 8192 || maxTokens !in 1..1024) return ""
        return request { editor, reply -> editor.generate(session, prompt, maxTokens, reply) }.orEmpty()
    }

    private fun request(send: (IDictationEditor, Reply) -> Unit): String? {
        check(Looper.myLooper() != Looper.getMainLooper())
        val editor = remote ?: return null
        val reply = Reply()
        pending = reply
        try {
            if (cancelled) return null
            send(editor, reply)
            if (!await(reply.done, 30)) {
                cancel()
                return null
            }
            return reply.value.takeUnless { cancelled }
        } catch (_: Exception) {
            cancel()
            return null
        } finally {
            pending = null
        }
    }

    private fun await(latch: CountDownLatch, seconds: Long): Boolean = try {
        latch.await(seconds, TimeUnit.SECONDS) && !cancelled
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    fun interrupt() {
        runCatching { remote?.interrupt(session) }
    }

    fun cancel() {
        cancelled = true
        connected.countDown()
        pending?.done?.countDown()
        runCatching { remote?.cancel(session) }
    }

    override fun close() {
        cancel()
        if (bound) {
            bound = false
            runCatching { app.unbindService(connection) }
        }
        remote = null
    }
}
