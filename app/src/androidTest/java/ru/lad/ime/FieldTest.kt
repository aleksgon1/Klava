package ru.lad.ime

import android.net.Uri
import android.text.InputType.*
import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.SurroundingText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import java.util.concurrent.FutureTask

@RunWith(AndroidJUnit4::class)
class FieldTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun field(type: Int, config: EditorInfo.() -> Unit = {}) =
        Field.read(EditorInfo().apply { inputType = type }.apply(config))

    @Test fun passwordsCodesAndUnknownTypesAreProtected() {
        val protected = listOf(
            field(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_PASSWORD),
            field(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
            field(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_PASSWORD),
            field(TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD),
            field(TYPE_CLASS_NUMBER) { hintText = "Введите ПИН-код" },
            field(TYPE_CLASS_TEXT) { label = "One-time code" },
            field(TYPE_CLASS_TEXT) { fieldName = "sms_code" },
            field(TYPE_CLASS_TEXT) { privateImeOptions = "otp" },
            field(TYPE_CLASS_NUMBER) { hintText = "CVV" },
            field(TYPE_NULL)
        )
        for ((i, profile) in protected.withIndex()) {
            assertTrue("Protected case $i", profile.locked)
            assertFalse(profile.swipeable)
            assertFalse(profile.suggestions)
            assertFalse(profile.learn)
        }
        val ordinary = field(TYPE_CLASS_TEXT) { hintText = "Spinning wheel" }
        assertFalse(ordinary.locked)
        assertTrue(ordinary.suggestions && ordinary.learn)
    }

    @Test fun flagsAreInterpretedWithinTheirInputClass() {
        val signed = field(TYPE_CLASS_NUMBER or TYPE_NUMBER_FLAG_SIGNED or TYPE_NUMBER_FLAG_DECIMAL)
        assertEquals("number", signed.kind)
        assertTrue(signed.signed && signed.decimal)
        assertFalse(signed.multi || signed.suggestions || signed.learn)
        val phone = field(TYPE_CLASS_PHONE)
        assertEquals("phone", phone.kind)
        assertFalse(phone.signed || phone.decimal || phone.suggestions || phone.learn)
        for (variation in listOf(TYPE_TEXT_VARIATION_EMAIL_ADDRESS, TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) {
            val email = field(TYPE_CLASS_TEXT or variation)
            assertEquals("email", email.kind)
            assertFalse(email.suggestions || email.learn)
        }
        val url = field(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_URI)
        assertEquals("url", url.kind)
        assertFalse(url.suggestions || url.learn)
        assertTrue(url.swipeable)
        assertFalse(url.spaceBetweenWords)
        val addressSearch = field(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_URI) {
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        assertTrue(addressSearch.swipeable && addressSearch.spaceBetweenWords)
        assertFalse(addressSearch.suggestions || addressSearch.learn)
        val silent = field(TYPE_CLASS_TEXT or TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        assertFalse(silent.suggestions || silent.learn)
        assertTrue(silent.swipeable)
        val anonymous = field(TYPE_CLASS_TEXT) { imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
        assertTrue(anonymous.suggestions)
        assertFalse(anonymous.learn)
    }

    @Test fun enterRespectsMultilineAndDeclaredActions() {
        val multi = field(TYPE_CLASS_TEXT or TYPE_TEXT_FLAG_MULTI_LINE) {
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        assertTrue(multi.multi)
        assertEquals(EditorInfo.IME_ACTION_NONE, multi.action)
        val blocked = field(TYPE_CLASS_TEXT) {
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }
        assertEquals(EditorInfo.IME_ACTION_NONE, blocked.action)
        val search = field(TYPE_CLASS_TEXT) { imeOptions = EditorInfo.IME_ACTION_SEARCH }
        assertEquals(EditorInfo.IME_ACTION_SEARCH, search.action)
        assertEquals("Поиск", search.enter)
        val custom = field(TYPE_CLASS_TEXT) { actionId = 73; actionLabel = "Открыть" }
        assertEquals(73, custom.action)
        assertEquals("Открыть", custom.enter)
    }

    // Use Android's actual Editable, Selection and BaseInputConnection commit/delete logic.
    // Only snapshot reporting and the two editor refusals are controlled by the test.
    private inner class Editor(text: String) : BaseInputConnection(View(context), true) {
        var offset = 0
        var hideSelection = false
        var noSurrounding = false
        var noContext = false
        var rejectCommit = false
        var commits = 0
        val content get() = checkNotNull(editable)
        init {
            content.append(text)
            Selection.setSelection(content, text.length)
        }
        override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText? =
            if (noSurrounding) null else SurroundingText(content.toString(), Selection.getSelectionStart(content),
                Selection.getSelectionEnd(content), offset)
        override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? =
            if (noContext) null else super.getTextBeforeCursor(length, flags)
        override fun getTextAfterCursor(length: Int, flags: Int): CharSequence? =
            if (noContext) null else super.getTextAfterCursor(length, flags)
        override fun getSelectedText(flags: Int): CharSequence? =
            if (hideSelection) null else super.getSelectedText(flags)
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            commits++
            return !rejectCommit && super.commitText(text, newCursorPosition)
        }
    }

    private fun inEditor(block: () -> Unit) {
        val task = FutureTask<Unit> { block() }
        instrumentation.runOnMainSync(task)
        task.get()
    }

    @Test fun gesturesUseRelativeTextWithoutPermittingAbsoluteEdits() = inEditor {
        for (missing in listOf(true, false)) {
            val editor = Editor("Найти ").apply { offset = -1; noSurrounding = missing }
            val io = FieldIO(editor, 7)
            assertNull(io.snapshot())
            val mark = checkNotNull(io.anchor())
            assertEquals("Найти ", mark.left)
            assertNull(mark.span())
            assertFalse(mark.matches(FieldIO(editor, 8).anchor()))
            assertTrue(mark.matches(io.anchor()))
            assertTrue(io.commitGesture(mark, "книгу") == true)
            assertEquals("Найти книгу", editor.content.toString())
            assertFalse(mark.matches(io.anchor()))
            val second = checkNotNull(io.anchor())
            editor.setSelection(1, 1)
            assertFalse(second.matches(io.anchor()))
            assertNull(io.commitGesture(second, "лишнее"))
            assertEquals("Найти книгу", editor.content.toString())
        }
    }

    @Test fun noReadbackGesturesStillCheckSelectionAndSession() = inEditor {
        val editor = Editor("Поле").apply { noSurrounding = true; noContext = true }
        val io = FieldIO(editor, 41)
        val hidden = checkNotNull(io.anchor())
        assertNull(hidden.span())
        assertTrue(hidden.matches(io.anchor()))
        assertFalse(hidden.matches(FieldIO(editor, 42).anchor()))
        io.selectionChanged()
        assertFalse(hidden.matches(io.anchor()))
        editor.setSelection(0, 4)
        val selected = checkNotNull(io.anchor())
        assertEquals("Поле", selected.selected)
        editor.setSelection(0, 2)
        assertFalse(selected.matches(io.anchor()))
        editor.hideSelection = true
        io.selectionChanged(0, 2)
        assertNull(io.anchor())
        assertNull(FieldIO(editor, 43, 0, 2).anchor())
    }

    @Test fun noReadbackAcceptsOwnCursorAcknowledgementAndRejectsUserMove() = inEditor {
        val editor = Editor("").apply { noSurrounding = true; noContext = true }
        val io = FieldIO(editor, 3, 0, 0)
        assertTrue(io.commitGesture(checkNotNull(io.anchor()), "доброе") == true)
        val second = checkNotNull(io.anchor())
        io.selectionChanged(6, 6)
        assertTrue(io.commitGesture(second, " утро") == true)
        val third = checkNotNull(io.anchor())
        editor.setSelection(2, 2)
        io.selectionChanged(2, 2)
        assertNull(io.commitGesture(third, "лишнее"))
        assertEquals("доброе утро", editor.content.toString())
    }

    @Test fun absoluteGestureAllowsOnlyCompatibleReadbackAtSamePosition() = inEditor {
        val editor = Editor("Красная площадь")
        val io = FieldIO(editor, 6)
        editor.setSelection(7, 7)
        val mark = checkNotNull(io.anchor())
        assertTrue(mark.matches(mark.copy(left = "ная", right = " пл")))
        assertFalse(mark.matches(mark.copy(left = "ная", right = " тр")))
        assertFalse(mark.matches(mark.copy(start = 4)))
        editor.setSelection(0, 7)
        assertFalse(mark.matches(io.anchor()))
        val selection = checkNotNull(io.anchor())
        assertTrue(selection.matches(io.anchor()))
        assertTrue(io.commitGesture(selection, "Новая") == true)
        assertEquals("Новая площадь", editor.content.toString())
    }

    @Test fun graphemeNavigationAndDeletion() = inEditor {
        for (cluster in listOf("е\u0301", "👨‍👩‍👧‍👦", "👍🏽", "🇷🇺", "❤️", "1️⃣")) {
            val text = "а" + cluster + "б"
            val editor = Editor(text)
            val io = FieldIO(editor, 1)
            val after = 1 + cluster.length
            assertEquals(1, FieldIO.boundary(text, after, -1))
            assertEquals(after, FieldIO.boundary(text, 1, 1))
            assertTrue(editor.setSelection(after, after))
            assertEquals(1, io.move(-1, null))
            assertEquals(after, io.move(1, null))
            io.delete()
            assertEquals("аб", editor.content.toString())
        }
    }

    @Test fun staleSessionOrChangedFieldNeverReceivesResult() = inEditor {
        val editor = Editor("Пример")
        val io = FieldIO(editor, 11L)
        val initial = checkNotNull(io.snapshot())
        assertFalse(FieldIO(editor, 12L).replace(initial, "Пример", "Пример."))
        assertTrue(editor.setSelection(1, 1))
        assertFalse(io.replace(initial, "Пример", "Пример."))
        assertTrue(editor.setSelection(6, 6))
        editor.content.replace(0, 1, "п")
        assertFalse(io.replace(initial, "Пример", "Пример."))
        assertEquals(0, editor.commits)
        assertEquals("пример", editor.content.toString())
        editor.offset = -1
        assertNull(io.snapshot())
    }

    @Test fun replaceOnlySelectedOrVerifiedSuffix() = inEditor {
        val editor = Editor("Здесь пример!")
        val io = FieldIO(editor, 21L)
        assertTrue(editor.setSelection(6, 12))
        val range = checkNotNull(io.snapshot())
        assertEquals("пример", range.segment())
        assertFalse(io.replace(range, "чужой", "ответ"))
        assertTrue(io.replace(range, "пример", "текст"))
        assertEquals("Здесь текст!", editor.content.toString())
        assertFalse(io.replace(range, "пример", "ещё раз"))
        val cursor = checkNotNull(io.snapshot())
        assertTrue(io.replace(cursor, "текст", "пример"))
        assertEquals("Здесь пример!", editor.content.toString())
        assertEquals(2, editor.commits)
    }

    @Test fun editorRefusalPreservesOriginalAndCursor() = inEditor {
        val editor = Editor("Мой текст")
        val io = FieldIO(editor, 31L)
        val range = checkNotNull(io.snapshot())
        editor.hideSelection = true
        assertFalse(io.replace(range, "текст", "ответ"))
        assertEquals(0, editor.commits)
        assertEquals(range, io.snapshot())
        editor.hideSelection = false
        editor.rejectCommit = true
        assertFalse(io.replace(range, "текст", "ответ"))
        assertEquals(1, editor.commits)
        assertEquals(range, io.snapshot())
        assertEquals("Мой текст", editor.content.toString())
    }

    @Test fun emojifyAcceptsOnlyInsertionsAtSentenceBoundaries() {
        val original="С днём рождения!  Hello, cafe\u0301 👩‍💻."
        val plan=EmojiPlan(original)
        val glyphs=listOf("🎂","🤗","❤️")
        val out=plan.apply("1 🎂\n2 🤗\n9 ❤️\nТекст с другим смыслом",glyphs){null}
        assertEquals("С днём рождения!🎂  Hello, cafe\u0301 👩‍💻.🤗",out)
        assertEquals(original,out.replace("🎂","").replace("🤗",""))
        assertEquals(original,plan.apply("1 abc\n0 🎂",glyphs){null})
    }

    @Test fun corruptImportCannotReplaceExistingFile() {
        val temp = Files.createTempDirectory(context.cacheDir.toPath(), "lad-import-").toFile()
        val incoming = temp.resolve("incoming.bin")
        val isolated = temp.resolve("models")
        try {
            check(isolated.mkdir())
            synchronized(Models) {
                val original = Models.dir
                try {
                    Models.dir = isolated
                    val tokens = Models.get("tokens")
                    val previous = "untouched test fixture".encodeToByteArray()
                    tokens.path.writeBytes(previous)
                    // The length is correct. SHA-256 must still reject this candidate.
                    incoming.writeBytes(ByteArray(tokens.size.toInt()) { 42 })
                    val problem = runCatching { Models.install(context, Uri.fromFile(incoming)) }.exceptionOrNull()
                    assertTrue("Import must reach checksum validation", problem is NoSuchElementException ||
                        problem is IllegalArgumentException)
                    assertArrayEquals(previous, tokens.path.readBytes())
                    assertEquals(listOf(tokens.file), isolated.list()?.toList())
                } finally {
                    Models.dir = original
                }
                assertEquals(original, Models.dir)
            }
        } finally {
            isolated.listFiles()?.forEach { it.delete() }
            isolated.delete()
            incoming.delete()
            temp.delete()
        }
    }

    @LargeTest
    @Test fun installedFilesMatchSignedCatalogue() {
        val files = Models.all.filter { it.path.isFile }
        assumeTrue("No locally installed models", files.isNotEmpty())
        for (weight in files) {
            assertEquals(weight.file, weight.size, weight.path.length())
            assertTrue("Invalid SHA-256 for " + weight.file, Models.verify(weight))
        }
    }

    @LargeTest
    @Test fun reimportVerifiedPackagesWithoutOverwritingUserModels() {
        val files=Models.all.filter { it.installed }.associateWith { it.path }
        assumeTrue("Requires the complete test kit", files.size==Models.all.size)
        val folder=Files.createTempDirectory(context.cacheDir.toPath(),"lad-roundtrip-").toFile()
        try {
            synchronized(Models) {
                val saved=Models.dir
                try {
                    Models.dir=folder
                    for((w,source) in files){
                        assertFalse(w.installed)
                        assertEquals(w,Models.install(context,Uri.fromFile(source)))
                        assertTrue(w.installed)
                        if(w.id=="giga")assertFalse(Models.ready("giga"))
                    }
                    assertTrue(Models.ready("giga"))
                    assertTrue(Models.ready("whisper"))
                    assertTrue(Models.ready("qwen"))
                    val tokens=Models.get("tokens")
                    assertTrue(tokens.path.delete())
                    assertFalse(Models.ready("giga"))
                    Models.install(context,Uri.fromFile(files.getValue(tokens)))
                    assertTrue(Models.ready("giga"))
                } finally { Models.dir=saved }
            }
        } finally {
            folder.listFiles()?.forEach { it.delete() }
            folder.delete()
        }
    }
}
