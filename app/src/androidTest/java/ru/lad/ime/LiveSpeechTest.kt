package ru.lad.ime

import android.app.Instrumentation
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** The real segmentation, recognition and editor path, with only the microphone replaced. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class LiveSpeechTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefix = "До "
    private val suffix = " после"

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun report(message: String) {
        instrumentation.sendStatus(2, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nLAD_LIVE $message\n")
        })
    }

    private fun recording(): ShortArray {
        val wav = instrumentation.context.assets.open("ru.wav").use { it.readBytes() }
        val pcm = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        check(wav.decodeToString(36, 40) == "data" && pcm.getInt(40) == wav.size - 44)
        check(pcm.getShort(20).toInt() == 1 && pcm.getShort(22).toInt() == 1)
        check(pcm.getInt(24) == SpeechSegments.RATE && pcm.getShort(34).toInt() == 16)
        pcm.position(44)
        return ShortArray(pcm.remaining() / 2) { pcm.short }
    }

    private data class Update(val ms: Long, val text: String, val isFinal: Boolean)

    private inner class Session {
        val editor = EditText(context).apply {
            setSingleLine(true)
            setText(prefix + suffix)
            setSelection(prefix.length)
        }
        val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
        val draft = VoiceDraft(FieldIO(connection, 1))
        val updates = mutableListOf<Update>()
        val errors = mutableListOf<String>()
        val first = CountDownLatch(1)
        val done = CountDownLatch(1)
        var closed = false
        val start = SystemClock.elapsedRealtime()
        val live = LiveSpeech(context, streaming = true, raw = false, fallback = null, lang = "ru",
            onText = { text, isFinal, overlap ->
                if (closed || done.count == 0L) errors += "Text after close or onDone"
                if (overlap) errors += "Unexpected overlap for short recording"
                if (Looper.myLooper() != Looper.getMainLooper()) {
                    errors += "Text callback off main thread"
                } else {
                    val applied = if (isFinal) draft.commit(text) else draft.show(text)
                    val at = SystemClock.elapsedRealtime() - start
                    val span = BaseInputConnection.getComposingSpanStart(editor.text)
                    if (!applied || text.isBlank() || editor.text.toString() != prefix + text + suffix ||
                        span != (if (isFinal) -1 else prefix.length)) errors += "Invalid edit at $at ms"
                    updates += Update(at, text, isFinal)
                    if (!isFinal) first.countDown()
                }
            },
            onError = { errors += it; first.countDown(); done.countDown() },
            onDone = { done.countDown() }
        )
        val segments = SpeechSegments(live::partial, live::complete)

        fun close() {
            if (closed) return
            closed = true
            live.close()
            segments.clear()
            draft.cancel()
        }
    }

    private fun session(test: (Session) -> Unit) {
        val session = main { Session() }
        try {
            test(session)
        } finally {
            main { session.close(); session.connection.closeConnection() }
        }
    }

    @Test fun liveDraftIsReplacedByOneFinalInSingleLineField() {
        val pcm = recording()
        val duration = pcm.size * 1000L / SpeechSegments.RATE
        session { s ->
            for (offset in pcm.indices step SpeechSegments.FRAME) {
                val end = minOf(offset + SpeechSegments.FRAME, pcm.size)
                val due = s.start + end * 1000L / SpeechSegments.RATE
                val wait = due - SystemClock.elapsedRealtime()
                if (wait > 0) SystemClock.sleep(wait)
                val frame = pcm.copyOfRange(offset, end)
                main { s.segments.accept(frame) }
            }
            main { s.segments.finish(); s.live.finish() }
            assertTrue("Missing onDone", s.done.await(30, TimeUnit.SECONDS))
            val updates = main {
                assertTrue(s.errors.joinToString(), s.errors.isEmpty())
                s.updates.toList()
            }
            report("durationMs=$duration " + updates.joinToString(" ") {
                "${it.ms}ms ${if (it.isFinal) "final" else "draft"}=«${it.text}»"
            })
            val drafts = updates.filterNot { it.isFinal }
            assertTrue("Expected visible speech well before the recording ends",
                drafts.any { it.ms <= duration - 640 })
            assertTrue("Expected a changing preview", drafts.map { it.text }.distinct().size >= 2)
            assertEquals(1, updates.count { it.isFinal })
            assertTrue(updates.last().isFinal)
            val text = updates.last().text
            val words = Regex("\\p{L}+").findAll(text.lowercase()).map { it.value }.toList()
            assertTrue("Incomplete or repeated phrase", words.size >= 5 && words.distinct() == words)
            main {
                s.close()
                assertEquals(prefix + text + suffix, s.editor.text.toString())
                assertEquals(prefix.length + text.length, s.editor.selectionStart)
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(s.editor.text))
            }
        }
    }

    @Test fun cancelWithPendingAudioRestoresOriginalField() {
        val pcm = recording()
        val split = 20 * SpeechSegments.RATE * 160 / 1000
        session { s ->
            main { s.segments.accept(pcm, split) }
            assertTrue("No draft to cancel", s.first.await(30, TimeUnit.SECONDS))
            val count = main {
                assertTrue(s.errors.joinToString(), s.errors.isEmpty())
                assertTrue(s.updates.isNotEmpty() && s.updates.none { it.isFinal })
                assertEquals(prefix.length, BaseInputConnection.getComposingSpanStart(s.editor.text))
                val before = s.updates.size
                // Queue the rest of the utterance and cancel in the same UI turn.
                s.segments.accept(pcm.copyOfRange(split, pcm.size))
                s.close()
                assertEquals(prefix + suffix, s.editor.text.toString())
                before
            }
            // Drain the decoder and then the UI queue without guessing a delay.
            Engines.worker.submit {}.get(30, TimeUnit.SECONDS)
            main {
                assertTrue(s.errors.joinToString(), s.errors.isEmpty())
                assertEquals(count, s.updates.size)
                assertEquals(prefix + suffix, s.editor.text.toString())
                assertEquals(prefix.length, s.editor.selectionStart)
                assertEquals(prefix.length, s.editor.selectionEnd)
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(s.editor.text))
            }
            report("cancelledAfterDrafts=$count originalRestored=true lateUpdates=0")
        }
    }
}
