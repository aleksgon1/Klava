package ru.lad.ime

import android.text.InputType
import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.SurroundingText
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.FutureTask

@RunWith(AndroidJUnit4::class)
class VoiceDraftTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun inEditor(block: () -> Unit) {
        val task = FutureTask<Unit> { block() }
        instrumentation.runOnMainSync(task)
        task.get()
    }

    @Test fun singleAndMultilineReplaceInPlaceAndKeepConfirmedSegments() = inEditor {
        for (flags in listOf(0, InputType.TYPE_TEXT_FLAG_MULTI_LINE)) {
            val editor = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or flags
                setText("До конца")
                setSelection(2)
            }
            val ic = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
            val draft = VoiceDraft(FieldIO(ic, 1))
            assertTrue(draft.show(" са"))
            assertEquals("До са конца", editor.text.toString())
            assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
            assertTrue(draft.show(" самого"))
            assertTrue(draft.show(" самого"))
            assertEquals("До", draft.before)
            assertEquals("До самого конца", editor.text.toString())
            assertTrue(draft.commit(" самого"))
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
            assertEquals("До самого", draft.before)
            assertTrue(draft.show(" следующего"))
            draft.cancel()
            draft.cancel()
            assertEquals("До самого конца", editor.text.toString())
            assertEquals("До самого".length, editor.selectionStart)
            assertTrue(draft.current())
        }
    }

    private inner class Editor(text: String) : BaseInputConnection(View(context), true) {
        val content get() = checkNotNull(editable)
        var dropSpan = false
        var rejectComposition = false
        var rejectCommit = false
        var unknownOffset = false
        var ignoreWrite = false
        var failAfterWrite = false
        var compositions = 0
        init {
            content.append(text)
            Selection.setSelection(content, text.length)
        }
        override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText {
            val start = Selection.getSelectionStart(content)
            val end = Selection.getSelectionEnd(content)
            val from = maxOf(0, minOf(start, end) - beforeLength)
            val to = minOf(content.length, maxOf(start, end) + afterLength)
            return SurroundingText(content.substring(from, to), start - from, end - from,
                if (unknownOffset) -1 else from)
        }
        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            compositions++
            if (rejectComposition) return false
            if (ignoreWrite) return true
            val result = super.setComposingText(text, newCursorPosition)
            if (dropSpan) super.finishComposingText()
            return result && !failAfterWrite
        }
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
            !rejectCommit && super.commitText(text, newCursorPosition) && !failAfterWrite
        fun draft() = VoiceDraft(FieldIO(this, 2))
    }

    @Test fun notesUseOneExplicitWriteAndNeverComposeEvenAfterMultiplePauses() = inEditor {
        assertTrue(VoiceDraft.deferFor("com.hihonor.notepad", "auto"))
        assertFalse(VoiceDraft.deferFor("com.hihonor.notepad", "inline"))
        assertFalse(VoiceDraft.deferFor("org.telegram.messenger", "auto"))
        assertTrue(VoiceDraft.deferFor("ru.lad.ime", "panel"))
        for (unknown in listOf(false, true)) {
            val editor = Editor("План").apply { rejectComposition = true; unknownOffset = unknown }
            val draft = VoiceDraft(FieldIO(editor, 5), deferred = true)
            assertFalse(draft.show(" поку"))
            assertTrue(draft.commit(" покупок."))
            assertFalse(draft.show(" Нужно"))
            assertTrue(draft.commit(" Купить хлеб."))
            assertEquals("План", editor.content.toString())
            assertEquals(0, editor.compositions)
            assertEquals(" покупок. Купить хлеб.", draft.finishPanel())
            assertNull(draft.finishPanel())
            assertEquals("План покупок. Купить хлеб.", editor.content.toString())
            assertEquals(0, editor.compositions)
        }
    }

    @Test fun notesCancelMoveAndLostAcknowledgementNeverDuplicateOrOverwrite() = inEditor {
        val editor = Editor("Текст")
        fun staged() = VoiceDraft(FieldIO(editor, 8), deferred = true).apply { assertTrue(commit(" ещё")) }
        val cancelled = staged()
        cancelled.cancel()
        assertNull(cancelled.finishPanel())
        val moved = staged()
        Selection.setSelection(editor.content, 0, 3)
        assertNull(moved.finishPanel())
        assertEquals("Текст", editor.content.toString())
        Selection.setSelection(editor.content, editor.content.length)
        val uncertain = staged()
        editor.failAfterWrite = true
        assertNull(uncertain.finishPanel())
        assertNull(uncertain.finishPanel())
        assertEquals("Текст ещё", editor.content.toString())
    }

    @Test fun lostComposingSpanAndLongContextDoNotCauseDuplication() = inEditor {
        val prefix = "Привет 👋".repeat(180)
        val editor = Editor(prefix).apply { dropSpan = true }
        val draft = editor.draft()
        assertTrue(draft.show(" мир"))
        assertTrue(draft.show(" мой мир"))
        assertTrue(draft.show(" мой"))
        assertTrue(draft.commit(" мой друг!"))
        assertEquals(prefix + " мой друг!", editor.content.toString())
        assertTrue(draft.show(" черновик"))
        draft.cancel()
        assertEquals(prefix + " мой друг!", editor.content.toString())
    }

    @Test fun refusedAndSilentlyIgnoredComposingFallBackToOneFinalWrite() = inEditor {
        for (ignore in listOf(false, true)) {
            val editor = Editor("Раз").apply { rejectComposition = !ignore; ignoreWrite = ignore }
            val draft = editor.draft()
            assertFalse(draft.show(" дв"))
            assertFalse(draft.show(" два"))
            assertTrue(draft.current())
            assertEquals(1, editor.compositions)
            assertEquals("Раз", editor.content.toString())
            assertTrue(draft.commit(" два"))
            assertEquals("Раз два", editor.content.toString())
        }
    }

    @Test fun rejectedRevisionOrFinalDoesNotLeaveADuplicate() = inEditor {
        val editor = Editor("А")
        val draft = editor.draft()
        assertTrue(draft.show(" б"))
        editor.rejectComposition = true
        assertFalse(draft.show(" в"))
        assertTrue(draft.current())
        assertEquals("А", editor.content.toString())
        assertTrue(draft.commit(" в"))
        editor.rejectComposition = false
        val next = editor.draft()
        assertTrue(next.show(" г"))
        editor.rejectCommit = true
        assertFalse(next.commit(" д"))
        assertTrue(next.current())
        assertEquals("А в", editor.content.toString())
        assertEquals(3, Selection.getSelectionStart(editor.content))
    }

    @Test fun acknowledgementIsBasedOnActualText() = inEditor {
        val editor = Editor("").apply { failAfterWrite = true }
        val draft = editor.draft()
        assertTrue(draft.show("Привет"))
        assertTrue(draft.commit("Привет!"))
        draft.cancel()
        assertEquals("Привет!", editor.content.toString())
    }

    @Test fun movedCaretOrChangedSurroundingTextInvalidatesTheDraft() = inEditor {
        for (move in listOf(true, false)) {
            val editor = Editor("А!").apply { setSelection(1, 1) }
            val draft = editor.draft()
            assertTrue(draft.show(" б"))
            if (move) editor.setSelection(0, 0) else editor.content.replace(3, 4, "?")
            val before = editor.content.toString()
            assertFalse(draft.current())
            editor.setSelection(3, 3)
            assertFalse(draft.show(" в"))
            assertFalse(draft.commit(" г"))
            draft.cancel()
            assertEquals(before, editor.content.toString())
        }
    }

    @Test fun selectionAndUnverifiablePositionsBlockAutomaticWrites() = inEditor {
        val editor = Editor("Слово")
        editor.setSelection(0, 5)
        val selected = editor.draft()
        assertTrue(selected.selected)
        assertFalse(selected.show("Тест"))
        assertFalse(selected.commit("Тест"))
        editor.setSelection(5, 5)
        editor.unknownOffset = true
        val hidden = editor.draft()
        assertTrue(hidden.current())
        assertFalse(hidden.show("Тест"))
        assertFalse(hidden.commit("Тест"))
        editor.setSelection(1, 2)
        assertFalse(hidden.current())
        assertEquals("Слово", editor.content.toString())
    }
}
