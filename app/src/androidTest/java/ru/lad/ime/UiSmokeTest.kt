@file:Suppress("DEPRECATION")

package ru.lad.ime

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask

/**
 * Exercises the installed service and real InputConnection without changing the system IME.
 * WindowInspector only sees windows of this process. LadIme and Trainer share that process.
 * Key locations come from the same virtual buttons that are exposed to TalkBack.
 */
@RunWith(AndroidJUnit4::class)
class UiSmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun <T : Any> await(what: String, timeoutMs: Long = 12_000, probe: () -> T?): T {
        val until = SystemClock.uptimeMillis() + timeoutMs
        do {
            main(probe)?.let { return it }
            SystemClock.sleep(60)
        } while (SystemClock.uptimeMillis() < until)
        throw AssertionError("Timed out waiting for $what")
    }

    private fun View.tree(): Sequence<View> = sequence {
        yield(this@tree)
        val parent = this@tree as? ViewGroup ?: return@sequence
        for (i in 0 until parent.childCount) yieldAll(parent.getChildAt(i).tree())
    }

    private fun launch(type: Class<out Activity>): Activity {
        val intent = Intent(context, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        return instrumentation.startActivitySync(intent).also { instrumentation.waitForIdleSync() }
    }

    @Test fun homeOpensTheTrainingEditor() {
        val home = launch(Home::class.java)
        val monitor = instrumentation.addMonitor(Trainer::class.java.name, null, false)
        var trainer: Activity? = null
        try {
            val link = await("Home navigation") {
                val labels = home.window.decorView.tree().filterIsInstance<TextView>().toList()
                if (labels.none { it.text.toString() == "Клавдия" }) null
                else labels.firstOrNull { it.text.toString() == "Проверить редактор" }
            }
            main {
                var button: View = link
                while (!button.isClickable) button = button.parent as View
                assertTrue(button.performClick())
            }
            val opened = requireNotNull(monitor.waitForActivityWithTimeout(12_000)) { "Trainer did not start" }
            trainer = opened
            await("both Trainer input fields") {
                opened.window.decorView.tree().filterIsInstance<EditText>().toList().takeIf { it.size == 2 }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            main { trainer?.finish(); home.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun withKeyboard(setup: Boolean = false, run: (Activity, EditText, EditText, KeysView) -> Unit) {
        val selected = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        assumeTrue("Enable and select LadIme on the test emulator first",
            selected != null && ComponentName.unflattenFromString(selected) == ComponentName(context, LadIme::class.java))
        val trainer = if (setup) launch(Home::class.java) else launch(Trainer::class.java)
        try {
            if (trainer is Home) {
                await("setup visible") {
                    trainer.window.decorView.tree().filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Клавдия" }
                }
                main { trainer.show(Section.SETUP) }
            }
            val fields = await("Trainer focus") {
                if (!trainer.hasWindowFocus()) null else
                    trainer.window.decorView.tree().filterIsInstance<EditText>().toList().takeIf { it.size == (if (setup) 1 else 2) }
            }
            focus(trainer, fields[0])
            val view = await("visible LadIme (show the software keyboard on the emulator)") {
                WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.tree() }
                    .filterIsInstance<KeysView>().firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
            }
            await("active keyboard") { space(view) }
            run(trainer, fields.first(), fields.last(), view)
        } finally {
            main { trainer.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun focus(activity: Activity, field: EditText) {
        main {
            assertTrue(field.requestFocus())
            activity.window.insetsController?.show(WindowInsets.Type.ime())
            requireNotNull(activity.getSystemService(InputMethodManager::class.java)).showSoftInput(field, 0)
        }
        instrumentation.waitForIdleSync()
    }

    private fun key(view: KeysView, match: (String) -> Boolean): AccessibilityNodeInfo? {
        val provider = requireNotNull(view.accessibilityNodeProvider)
        val count = provider.createAccessibilityNodeInfo(AccessibilityNodeProvider.HOST_VIEW_ID)?.childCount ?: 0
        for (id in 1..count) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            if (match(info.contentDescription.toString())) return info
            info.recycle()
        }
        return null
    }

    private fun space(view: KeysView): String? = key(view) { it.startsWith("Пробел, ") }
        ?.contentDescription?.toString()

    private fun touch(view: KeysView, key: AccessibilityNodeInfo, swipe: Boolean = false) {
        val bounds = Rect()
        key.getBoundsInParent(bounds)
        assertFalse(bounds.isEmpty)
        val start = SystemClock.uptimeMillis()
        fun dispatch(action: Int, x: Float) {
            val e = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, bounds.exactCenterY(), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(view.dispatchTouchEvent(e)) } finally { e.recycle() }
        }
        val x = bounds.exactCenterX()
        val end = if (!swipe) x else x + (if (x > view.width / 2f) -1 else 1) * view.width * .4f
        dispatch(MotionEvent.ACTION_DOWN, x)
        if (swipe) dispatch(MotionEvent.ACTION_MOVE, end)
        dispatch(MotionEvent.ACTION_UP, end)
        key.recycle()
    }

    private fun switchLanguage(view: KeysView) {
        val initial = await("space label") { space(view) }
        main {
            val globe = key(view) { it.startsWith("Перейти на ") }
            if (globe != null) touch(view, globe)
            else touch(view, requireNotNull(key(view) { it == initial }), swipe = true)
        }
        await("language switch") { space(view)?.takeIf { it != initial } }
    }

    @Test fun keyboardWarmsSpeechThenEditorAndReleasesBothOnHide() = withKeyboard { activity, field, _, view ->
        assumeTrue(Models.ready("qwen") && Store.bool("neuralCleanup") && Store.bool("streaming"))
        val ime = view.context as LadIme
        val reviser = LadIme::class.java.getDeclaredField("revise").apply { isAccessible = true }.get(ime) as Reviser
        val idle = Engines::class.java.getDeclaredField("idle").apply { isAccessible = true }
        val speech = await("GigaAM loaded before typing") {
            (idle.get(Engines) as? SpeechLink)?.takeIf { it.alive }
        }
        assertNull(main { reviser.editor })
        val key = await("letter") { key(view) { it.equals("к", true) || it.equals("k", true) } }
        main { touch(view, key) }
        val warm = await("Qwen loaded after first letter") { reviser.editor?.takeIf { it.ready } }
        assertEquals(1, main { field.text.length })
        assertSame(speech, idle.get(Engines))

        val confirmed = mutableListOf<String>()
        var preview = ""
        var done = false
        val cleanup = main {
            LiveCleanup(warm, true, { text, final ->
                if (final) confirmed.add(text) else preview = text
            }, {}, { done = true }).apply {
                start()
                input("Собственно говоря, я не могу в 15:30. Потом", false)
            }
        }
        try {
            await("correction while speaking") { true.takeIf { preview == "Я не могу в 15:30. Потом" } }
            main {
                assertTrue(confirmed.isEmpty())
                cleanup.input("Собственно говоря, я не могу в 15:30. Потом зайду", true)
                cleanup.finish()
            }
            await("last unfinished sentence on stop") { true.takeIf { done } }
            assertEquals(listOf("Я не могу в 15:30.", "Потом зайду"), confirmed)
        } finally {
            main { cleanup.close() }
        }
        main { activity.window.insetsController?.hide(WindowInsets.Type.ime()) }
        await("both models released") {
            true.takeIf { reviser.editor == null && warm.worker.isTerminated && !speech.alive }
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nKLAVDIA_IME_WARMUP_OK partial=true final=true released=true\n")
        })
    }

    @Test fun tapsInBothLanguagesReachTheSameEditorExactlyOnce() = withKeyboard { _, field, _, view ->
        val initial = await("language") { space(view) }
        val russian = initial.endsWith("русский")
        val words = if (russian) listOf("мир", "hi") else listOf("hi", "мир")
        var expected = ""
        fun type(ch: Char) {
            val info = await("keyboard button $ch") {
                key(view) { if (ch == ' ') it.startsWith("Пробел, ") else it.equals(ch.toString(), true) }
            }
            main { touch(view, info) }
            expected += ch
            val received = await("commit of character ${expected.length}") {
                field.text.toString().takeIf { it.length >= expected.length }
            }
            assertEquals(expected, received.lowercase())
        }
        try {
            words[0].forEach(::type)
            type(' ')
            switchLanguage(view)
            words[1].forEach(::type)
            instrumentation.waitForIdleSync()
            assertEquals(words.joinToString(" "), main { field.text.toString().lowercase() })
        } finally {
            if (main { space(view) } != initial) switchLanguage(view)
        }
    }

    private fun drawWord(view: KeysView, word: String) {
        val path = word.map { ch ->
            val info = requireNotNull(key(view) {
                if (ch == ' ') it.startsWith("Пробел, ") else it.equals(ch.toString(), true)
            })
            Rect().apply { info.getBoundsInParent(this); info.recycle() }
        }
        val start = SystemClock.uptimeMillis()
        var time = start
        fun sample(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(start, time, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
            time += 9
        }
        fun Rect.x() = exactCenterX() + width() * .08f
        fun Rect.y() = exactCenterY() - height() * .06f
        sample(MotionEvent.ACTION_DOWN, path.first().x(), path.first().y())
        val steps = if (' ' in word) 8 else 7
        for ((a,b) in path.zipWithNext()) for (tick in 1..steps) {
            val t = tick / 8f
            sample(MotionEvent.ACTION_MOVE, a.x() + (b.x() - a.x()) * t, a.y() + (b.y() - a.y()) * t)
        }
        sample(MotionEvent.ACTION_UP, path.last().x(), path.last().y())
    }

    @Test fun continuousSwipeAndPhraseGesture() = withKeyboard { _, field, _, view ->
        val initial = await("language") { space(view) }
        try {
            if (!initial.endsWith("русский")) switchLanguage(view)
            await("loaded predictor") { Store.predictor }
            main { drawWord(view, "привет мир") }
            val flow = await("one stroke for two words") { field.text.toString().takeIf { ' ' in it } }
            assertEquals("привет мир", flow.lowercase())
            main { field.text.clear() }
            instrumentation.waitForIdleSync()
            main { drawWord(view, "привет") }
            val phrase = await("gray continuation") {
                view.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                    it.isShown && it.contentDescription?.toString() == "Вставить продолжение как дела"
                }
            }
            main {
                val start = SystemClock.uptimeMillis()
                for ((i, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE,
                    MotionEvent.ACTION_UP).withIndex()) {
                    val e = MotionEvent.obtain(start, start + 40L * i, action,
                        phrase.width * (.10f + .40f * i), phrase.height * .5f, 0)
                    try { assertTrue(phrase.dispatchTouchEvent(e)) } finally { e.recycle() }
                }
            }
            assertEquals("привет как дела", main { field.text.toString().lowercase() })
        } finally {
            if (main { space(view) } != initial) switchLanguage(view)
        }
    }

    @Test fun twoManualCorrectionsTeachTheSharedDictionary() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ladRepairsProbe") == "true")
        assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        withKeyboard { activity, _, field, view ->
            val first = "кирило"
            val second = "кирилл"
            val initial = await("language") { space(view) }
            val settings = Store.string("learn", "false")
            assumeTrue(Store.entries.none { it.word.equals(first, true) || it.word.equals(second, true) })
            try {
                main {
                    Store.set("learn", true)
                    field.imeOptions = EditorInfo.IME_ACTION_NONE
                }
                focus(activity, field)
                if (!initial.endsWith("русский")) switchLanguage(view)
                await("prediction ready") { Store.predictor }
                val ime = view.context as LadIme
                await("field allows personalization") {
                    ime.currentInputEditorInfo?.takeIf { it.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0 }
                }
                fun type(word: String) {
                    for ((index, letter) in word.withIndex()) {
                        main { touch(view, requireNotNull(key(view) { it.equals(letter.toString(), true) })) }
                        await("manual replacement character ${index+1}") {
                            field.text.toString().takeIf { it.equals("Здесь "+word.take(index+1), true) }
                        }
                    }
                    main { touch(view, requireNotNull(key(view) { it.startsWith("Пробел, ") })) }
                    await("manual replacement separator") { true.takeIf { field.text.toString().endsWith(" ") } }
                }
                repeat(2) { i ->
                    main {
                        field.setText("Здесь $first")
                        field.setSelection(6, field.length())
                    }
                    instrumentation.waitForIdleSync()
                    await("editor confirmed selection") {
                        ime.currentInputConnection?.getSelectedText(0)?.takeIf { it.toString() == first }
                    }
                    type(second)
                    await("confirmed replacement ${i+1}") {
                        Store.entries.firstOrNull { it.scope == "swap:normal:$first" && it.weight == i+1 }
                    }
                    assertEquals(if (i == 0) first else second, Store.personalize(first, "normal"))
                }
                main { field.setText("Здесь "); field.setSelection(field.length()) }
                instrumentation.waitForIdleSync()
                // setText may restart input asynchronously, after the UI queue is idle.
                // Confirm the new cursor through the IME before sending the first tap.
                await("editor confirmed fresh prefix") {
                    if (!ime.isInputViewShown) null else ime.currentInputConnection
                        ?.getTextBeforeCursor(32, 0)?.takeIf { it.toString() == "Здесь " }
                }
                type(first)
                await("automatic correction of a learned word") {
                    field.text.toString().takeIf { it.equals("Здесь $second ", true) }
                }
                main { Store.set("learn", false) }
                assertEquals(first, Store.personalize(first, "normal"))
            } finally {
                main {
                    Store.set("learn", settings)
                    Store.change {
                        Store.entries.filter { it.word.equals(second, true) || it.word.equals(first, true) }
                            .forEach { delete(it) }
                    }
                }
                if (main { space(view) } != initial) switchLanguage(view)
            }
        }
    }

    @Test fun strokeReplacementsAndNextWordsAreSeparateAndRapidStrokesStayOrdered() = withKeyboard(
        setup = InstrumentationRegistry.getArguments().getString("ladTypingProbe") != null
    ) { _, field, _, view ->
        val initial = await("language") { space(view) }
        fun choice(prefix: String) = view.rootView.tree().filterIsInstance<TextView>().firstOrNull {
            it.isShown && it.isClickable && it.contentDescription?.toString()?.startsWith(prefix) == true
        }
        try {
            if (!initial.endsWith("русский")) switchLanguage(view)
            await("loaded predictor") { Store.predictor }
            main { drawWord(view, "привет") }
            val replacement = await("swipe and replacements") {
                choice("Заменить ")?.takeIf { field.text.toString().equals("привет", true) }
            }
            await("next word displayed alongside replacements") { choice("Следующее слово ") }
            val mode = InstrumentationRegistry.getArguments().getString("ladTypingProbe")
            if (mode in listOf("wide","narrow") && android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {
                instrumentation.waitForIdleSync()
                SystemClock.sleep(270)
                val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                java.io.File(context.cacheDir, "typing-$mode.png").outputStream().use {
                    screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                screen.recycle()
            }
            val alternative = main { replacement.text.toString().also { assertTrue(replacement.performClick()) } }
            assertEquals(alternative, main { field.text.toString() })
            val next = await("refreshed suggestions") { choice("Следующее слово ") }
            val accepted = main { next.text.toString().also { assertTrue(next.performClick()) } }
            assertEquals("$alternative $accepted".lowercase(), main { field.text.toString().lowercase() })
            main { field.text.clear() }
            instrumentation.waitForIdleSync()
            main {
                drawWord(view, "доброе")
                drawWord(view, "утро")
            }
            val result = await("both strokes") { field.text.toString().takeIf { ' ' in it } }
            assertEquals("доброе утро", result.lowercase())
        } finally {
            if (main { space(view) } != initial) switchLanguage(view)
        }
    }

    @Test fun searchWithNoSuggestionsAcceptsStrokesWithoutLearning() = withKeyboard { activity, first, search, view ->
        main {
            search.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            search.imeOptions = EditorInfo.IME_ACTION_SEARCH
            search.setText("старый запрос")
        }
        focus(activity, search)
        await("search editor") { key(view) { it == "Поиск" } }
        val initial = await("language") { space(view) }
        try {
            if (!initial.endsWith("русский")) switchLanguage(view)
            await("loaded predictor") { Store.predictor }
            val personal = Store.personal(true, "normal")
            main { search.selectAll() }
            instrumentation.waitForIdleSync()
            main {
                drawWord(view, "доброе")
                drawWord(view, "утро")
            }
            await("search phrase") { search.text.toString().takeIf { it.equals("доброе утро", true) } }
            main {
                assertTrue(first.text.isEmpty())
                assertFalse(view.rootView.tree().any {
                    val hint = it.contentDescription?.toString().orEmpty()
                    it.isShown && (hint.startsWith("Заменить ") || hint.startsWith("Следующее слово "))
                })
            }
            assertEquals(personal, Store.personal(true, "normal"))
        } finally {
            if (main { space(view) } != initial) switchLanguage(view)
        }
    }

    @Test fun fastSpaceKeepsCorrectionAndUndoInOrder() = withKeyboard { _, field, _, view ->
        val initial = await("language") { space(view) }
        try {
            if (!initial.endsWith("русский")) switchLanguage(view)
            await("loaded predictor") { Store.predictor }
            fun tap(label: String) = touch(view, requireNotNull(key(view) { it.equals(label, true) }))
            // Both the separator and next letter arrive before a main-thread result can run.
            main {
                "прмвнт".forEach { tap(it.toString()) }
                tap("Пробел, русский")
                tap("м")
            }
            val result = await("corrected phrase") { field.text.toString().takeIf { it.length >= 8 } }
            assertEquals("привет м", result.lowercase())
            main { field.text.clear() }
            instrumentation.waitForIdleSync()
            main {
                "првиет".forEach { tap(it.toString()) }
                tap("Пробел, русский")
                tap("Удалить слева")
            }
            await("undo in input order") { field.text.toString().takeIf { it.equals("првиет ", true) } }
        } finally {
            if (main { space(view) } != initial) switchLanguage(view)
        }
    }

    @Test fun layoutButtonsAndSystemBarClearance() {
        val mode = InstrumentationRegistry.getArguments().getString("ladLayoutProbe")
        assumeTrue(mode == "wide" || mode == "narrow")
        assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        withKeyboard(setup = true) { _, field, _, view ->
            val initial = await("current language") { space(view) }
            val wide = mode == "wide"
            fun buttons(text: String): List<AccessibilityNodeInfo> {
                val provider = requireNotNull(view.accessibilityNodeProvider)
                val total = provider.createAccessibilityNodeInfo(AccessibilityNodeProvider.HOST_VIEW_ID)?.childCount ?: 0
                return (1..total).mapNotNull { provider.createAccessibilityNodeInfo(it) }
                    .filter { it.contentDescription.toString().equals(text, true) }
            }
            fun rect(key: AccessibilityNodeInfo) = Rect().also { key.getBoundsInParent(it) }
            fun verify(ru: Boolean) {
                val lang = if (ru) "ru" else "en"
                val leading = if (ru) "ё" else "Обратный апостроф"
                val first = if (ru) "я" else "z"
                val pair = if (ru) "нгроит" else "tyghvb"
                await("active geometry") {
                    buttons(leading).singleOrNull()?.takeIf { buttons(pair[0].toString()).size == if(wide) 2 else 1 }
                }
                instrumentation.waitForIdleSync()
                SystemClock.sleep(420)
                val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                val room = main {
                    val lead = rect(buttons(leading).single())
                    assertEquals(0, lead.left)
                    assertEquals(lead.right, rect(buttons("1").single()).left)
                    assertEquals(rect(buttons(first).single()).left,
                        rect(requireNotNull(key(view) { it == "Смена регистра" || it == "Заглавная буква" })).right)
                    val location = IntArray(2)
                    view.getLocationOnScreen(location)
                    (screen.height - location[1] - view.height) / view.resources.displayMetrics.density
                }
                val file = java.io.File(context.cacheDir, "layout-$mode-$lang.png")
                file.outputStream().use { screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                screen.recycle()
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                        "\nLAD_LAYOUT mode=$mode lang=$lang gapDp=$room split=$wide\n")
                })
                assertTrue("Space below keys was $room dp", room >= NavigationRoom.DEFAULT_DP - 1)
                var typed = main { field.text.toString().lowercase() }
                fun tap(label: String, side: Int, actual: Char) {
                    main { touch(view, buttons(label)[side]) }
                    typed += actual
                    await("single $actual at side $side") { field.text.toString().lowercase().takeIf { it == typed } }
                }
                tap(leading, 0, if (ru) 'ё' else '`')
                tap(first, 0, first[0])
                for (ch in pair) {
                    main { assertEquals(if (wide) 2 else 1, buttons(ch.toString()).size) }
                    tap(ch.toString(), 0, ch)
                    if (wide) tap(ch.toString(), 1, ch)
                }
            }
            try {
                if (!initial.endsWith("русский")) switchLanguage(view)
                verify(true)
                main { field.text.clear() }
                switchLanguage(view)
                verify(false)
            } finally {
                if (main { space(view) } != initial) switchLanguage(view)
            }
        }
    }

    private fun checkScreenFlag(keys: KeysView, expected: Boolean) {
        val params = keys.rootView.layoutParams as WindowManager.LayoutParams
        assertEquals(WindowManager.LayoutParams.TYPE_INPUT_METHOD, params.type)
        assertEquals("Keep screen on for the IME window", expected,
            (params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
    }

    @Test fun activeDictationKeepsScreenOnPastTimeout() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ladScreenProbe") == "true")
        assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val timeout = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)
        assertTrue("Set a 15-second idle timeout on the test emulator", timeout in 1..15_000)
        val power = requireNotNull(context.getSystemService(PowerManager::class.java))
        // Keep the audio callbacks running through a long silence. Nothing in
        // this interval injects touches, changes device settings or wakes it.
        val fixture = VoiceInput.Fixture(ShortArray(SpeechSegments.RATE * 24))
        withKeyboard { _, field, _, keys ->
            try {
                val start = main {
                    assertTrue(power.isInteractive)
                    checkScreenFlag(keys, false)
                    VoiceInput.testAudio = fixture
                    val mic = keys.rootView.tree().first { it.isShown && it.contentDescription == "Диктовка" }
                    assertTrue(mic.performClick())
                    assertTrue(fixture.started)
                    checkScreenFlag(keys, true)
                    SystemClock.elapsedRealtime()
                }
                SystemClock.sleep(20_000)
                val elapsed = SystemClock.elapsedRealtime() - start
                main {
                    assertTrue(elapsed > timeout)
                    assertTrue("Display timed out during the recording", power.isInteractive)
                    assertTrue(keys.isShown && keys.getGlobalVisibleRect(Rect()))
                    assertTrue(fixture.delivered >= SpeechSegments.RATE * 18)
                    assertFalse(fixture.finished)
                    checkScreenFlag(keys, true)
                    val cancel = keys.rootView.tree().filterIsInstance<TextView>()
                        .first { it.isShown && it.text.toString() == "Отменить" }
                    assertTrue(cancel.performClick())
                    checkScreenFlag(keys, false)
                    assertTrue(field.text.isEmpty())
                }
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                        "\nLAD_SCREEN timeoutMs=$timeout idleMs=$elapsed interactive=true releasedAfterCancel=true\n")
                })
            } finally {
                main { VoiceInput.testAudio = null }
            }
        }
    }

    private fun selectedMenu(field: EditText, keys: KeysView): TextView {
        val ime = keys.context as LadIme
        main {
            field.setText("До пятницы после")
            field.setSelection(3, 10)
        }
        instrumentation.waitForIdleSync()
        await("selection in input connection") {
            ime.currentInputConnection?.getSelectedText(0)?.takeIf { it.toString() == "пятницы" }
        }
        main {
            assertTrue(keys.rootView.tree().first { it.isShown && it.contentDescription == "Диктовка" }.performClick())
        }
        return await("selected range menu") {
            keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                it.isShown && it.isClickable && it.text.toString() == "Перевести"
            }
        }
    }

    /** Run with RECORD_AUDIO denied. The test never changes permissions itself. */
    @Test fun selectionMenuWorksWithoutMicrophonePermission() {
        assumeTrue(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_DENIED)
        withKeyboard { _, field, _, keys ->
            selectedMenu(field, keys)
            main {
                assertEquals("До пятницы после", field.text.toString())
                assertEquals(3, field.selectionStart)
                assertEquals(10, field.selectionEnd)
                checkScreenFlag(keys, false)
            }
        }
    }

    @Test fun staleWritingMenuCannotUseAnotherRange() = withKeyboard { _, field, _, keys ->
        val previous = selectedMenu(field, keys)
        main { field.setSelection(field.length()) }
        await("menu dismissed after selection collapsed") { Unit.takeIf { !previous.isShown } }
        main {
            // Model a click queued on the old button before the selection moved.
            previous.performClick()
            assertFalse(keys.rootView.tree().filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() in setOf("Обработка…", "Применить", "Добавьте Qwen в разделе «Модели»")
            })
            assertEquals("До пятницы после", field.text.toString())
            assertEquals(field.length(), field.selectionStart)
        }
    }

    @Test fun longEditorResultCanBeUndone() = withKeyboard { _, field, _, keys ->
        val ime = keys.context as LadIme
        val old = "пятницы"
        val result = "длинное предложение. ".repeat(64)
        assertTrue(result.length > 1030)
        main {
            field.setText("До $old после")
            field.setSelection(3, 3 + old.length)
        }
        instrumentation.waitForIdleSync()
        await("selection before edit") { ime.currentInputConnection?.getSelectedText(0)?.takeIf { it.toString() == old } }
        main { assertTrue(requireNotNull(ime.currentInputConnection).commitText(result, 1)) }
        await("confirmed long replacement") {
            ime.currentInputConnection?.getTextBeforeCursor(result.length, 0)?.takeIf { it.toString() == result }
        }
        // Exercise the same undo path as a generated preview with deterministic output.
        val remember = LadIme::class.java.getDeclaredMethod("remember", String::class.java, String::class.java,
            java.lang.Boolean.TYPE).apply { isAccessible = true }
        val restore = LadIme::class.java.getDeclaredMethod("restore").apply { isAccessible = true }
        main {
            remember.invoke(ime, old, result, false)
            assertEquals(true, restore.invoke(ime))
        }
        await("full replacement restored") { Unit.takeIf { field.text.toString() == "До $old после" } }
    }

    @Test fun layoutPreviewChangesOnlySelectedWords() = withKeyboard { _, field, other, keys ->
        val input = "Ghbdtn, открой ПшеРги."
        val original = "До $input После"
        val ime = keys.context as LadIme
        val silence = VoiceInput.Fixture(ShortArray(SpeechSegments.FRAME))
        fun button(name: String) = keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
            it.isShown && it.isClickable && it.text.toString() == name
        }
        fun press(name: String) {
            val item = await(name) { button(name) }
            main { assertTrue(item.performClick()) }
        }
        try {
            await("dictionary ready for layout conversion") { Store.predictor }
            main {
                field.setText(original)
                field.setSelection(3, 3 + input.length)
                // Even an unexpected fallback to recording must never open the microphone.
                VoiceInput.testAudio = silence
            }
            instrumentation.waitForIdleSync()
            await("mixed-language selection") {
                ime.currentInputConnection?.getSelectedText(0)?.takeIf { it.toString() == input }
            }
            main {
                assertTrue(keys.rootView.tree().first { it.isShown && it.contentDescription == "Диктовка" }.performClick())
            }
            press("Раскладка")
            await("both words corrected in preview") {
                keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                    it.isShown && it.text.toString().endsWith("Привет, открой GitHub.")
                }
            }
            press("Вернуть")
            await("reverted just the first change") {
                keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                    it.isShown && it.text.toString().endsWith("Ghbdtn, открой GitHub.")
                }
            }
            main {
                assertEquals(original, field.text.toString())
                assertFalse(silence.started)
                checkScreenFlag(keys, false)
            }
            press("Применить")
            await("verified partial correction") {
                Unit.takeIf { field.text.toString() == "До Ghbdtn, открой GitHub. После" }
            }
            press("Отменить")
            await("restore only the edited range") { Unit.takeIf { field.text.toString() == original } }
            main { assertTrue(other.text.isEmpty()); assertFalse(silence.started) }
        } finally {
            main { VoiceInput.testAudio = null }
        }
    }

    @Test fun selectedTextGetsAPreviewBeforeTranslation() = previewSelection(false)

    @Test fun longSummaryKeepsDeadlinesAndCanBeUndone() = previewSelection(true)

    private fun previewSelection(summary:Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ladRepairsProbe") == "true")
        assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue(Models.ready("qwen"))
        withKeyboard { _, field, _, keys ->
            val facts = listOf("Ирина сдаёт отчёт 14 мая.", "Павел оплачивает счёт 16 мая.",
                "Запуск 20 мая отменили.", "Решили запускать 27 мая.")
            val selected = if(summary) "На встрече было 12 участников, обсуждали старый логотип. ".repeat(40) +
                facts.joinToString(" ") else "Завтра в пять, у главного входа."
            val original = "До $selected После"
            fun press(name: String) {
                val button = await(name, 35_000) {
                    keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                        it.isShown && it.isClickable && it.text.toString() == name
                    }
                }
                main { assertTrue(button.performClick()) }
            }
            main {
                field.setText(original)
                field.setSelection(3, original.indexOf(" После"))
            }
            instrumentation.waitForIdleSync()
            await("selection confirmed by editor") {
                (keys.context as LadIme).currentInputConnection?.getSelectedText(0)?.takeIf {
                    it.toString() == original.substring(3, original.indexOf(" После"))
                }
            }
            main { assertTrue(keys.rootView.tree().first { it.isShown && it.contentDescription == "Диктовка" }.performClick()) }
            press(if(summary)"Итоги" else "Перевести")
            await("preview", 35_000) {
                keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                    it.isShown && it.text.toString() == "Применить"
                }
            }
            main { assertEquals(original, field.text.toString()) }
            press("Применить")
            await("edited text in owned selection") {
                field.text.toString().takeIf { result ->
                    result.startsWith("До ") && result.endsWith(" После") &&
                        (if(summary) result.length < 500 && facts.all { it in result } else result.contains("tomorrow", true))
                }
            }
            press("Отменить")
            await("original selection restored") { Unit.takeIf { field.text.toString() == original } }
        }
    }

    @Test fun spokenRepairsCanBeRevertedIndependently() = exerciseRepairs(panel = false)

    @Test fun spokenCommandReplacesOnlyThisTake() = exerciseRepairs(panel = false, command = true)

    @Test fun spokenRepairInNotesPreservesSingleCommit() = exerciseRepairs(panel = true)

    /** Opt in on an emulator with Qwen installed. Uses only the generated WAV fixtures. */
    private fun exerciseRepairs(panel: Boolean, command: Boolean = false) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ladRepairsProbe") == "true")
        assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue(Models.ready("qwen"))
        val file = if (command) "commands.wav" else if (panel) "repairs.wav" else "repairs2.wav"
        val wave = instrumentation.context.assets.open(file).use { it.readBytes() }
        val pcm = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN)
        check(pcm.getShort(20).toInt() == 1 && pcm.getShort(22).toInt() == 1)
        check(pcm.getInt(24) == SpeechSegments.RATE && pcm.getShort(34).toInt() == 16)
        check(wave.decodeToString(36, 40) == "data" && pcm.getInt(40) == wave.size - 44)
        pcm.position(44)
        val fixture = VoiceInput.Fixture(ShortArray(pcm.remaining() / 2) { pcm.short })
        withKeyboard { _, field, _, keys ->
            val settings = mapOf(
                "streaming" to "true", "punctuation" to "auto", "removeFillers" to "true",
                "neuralCleanup" to "true", "fixRepairs" to "true", "post" to "false",
                "voiceStyle" to "normal", "voiceCommands" to command.toString(),
                "voiceDelivery" to if (panel) "panel" else "inline"
            )
            val previous = settings.keys.associateWith { Store.string(it) }
            val ime = keys.context as LadIme
            val reviser = LadIme::class.java.getDeclaredField("revise").apply { isAccessible = true }.get(ime) as Reviser
            fun button(name: String) = keys.rootView.tree().filterIsInstance<TextView>()
                .firstOrNull { it.isShown && it.isClickable && it.text.toString() == name }
            fun press(name: String) {
                val control = await(name) { button(name) }
                main { assertTrue(control.performClick()) }
            }
            fun expect(expected: String) {
                await("verified text after repair") { true.takeIf { field.text.toString() == expected } }
                main { assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text)) }
            }
            try {
                main {
                    for ((name, value) in settings) if (previous[name] != value) Store.set(name, value)
                    VoiceInput.testAudio = fixture
                    val mic = keys.rootView.tree().first { it.isShown && it.contentDescription == "Диктовка" }
                    assertTrue(mic.performClick())
                    assertTrue(fixture.started)
                }
                await("Qwen in memory") { reviser.editor?.takeIf { it.ready } }
                await("complete synthetic audio") { true.takeIf { fixture.delivered == fixture.samples.size } }
                if (panel) main {
                    assertTrue(field.text.isEmpty())
                    assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
                }
                press("Готово")
                if (command) {
                    await("command done", 25_000) { Unit.takeIf { button("Готово") == null } }
                    expect("Встреча в среду.")
                    main { checkScreenFlag(keys, false) }
                    return@withKeyboard
                }
                await("review after Qwen", 18_000) { button("Вернуть во вторник") }
                main { checkScreenFlag(keys, false) }
                val corrected = if (panel) "Встретимся в среду." else "Встретимся в среду, в 16:00."
                if (!panel) {
                    expect(corrected)
                    press("Вернуть во вторник")
                    expect("Встретимся во вторник, в 16:00.")
                    press("Вернуть в 15:00")
                    expect("Встретимся во вторник, в 15:00.")
                    press("Выбрать в среду")
                    expect("Встретимся в среду, в 15:00.")
                    press("Как сказано")
                    expect("Встретимся во вторник, ой, в среду, в 3. Нет, в 4 часа дня.")
                    press("Исправить")
                    expect("Встретимся в среду, в 15:00.")
                    press("Выбрать в 16:00")
                    expect(corrected)
                }
                press("Оставить")
                await("review closed") { true.takeIf { button("Оставить") == null } }
                expect(corrected)
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                        "\nKLAVDIA_REPAIRS_OK panel=$panel qwen=true output=«$corrected»\n")
                })
            } finally {
                main {
                    VoiceInput.testAudio = null
                    for ((name, value) in previous)
                        if (Store.string(name) != value) Store.set(name, value.ifEmpty { null })
                }
            }
        }
    }

    @Test fun pauseAndResumeInlineKeepsBothTakesOnce() = exerciseResume(panel = false)

    @Test fun pauseAndResumeNotesCommitsOnce() = exerciseResume(panel = true)

    @Test fun interruptedNoteRetainsUnfinishedPreview() = exerciseResume(panel = true, interrupted = true)

    /** Synthetic clips through the real decoder, with a different field between them. */
    private fun exerciseResume(panel: Boolean, interrupted: Boolean = false) {
        fun clip(name: String): VoiceInput.Fixture {
            val wave = instrumentation.context.assets.open(name).use { it.readBytes() }
            val pcm = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN)
            check(pcm.getShort(20).toInt() == 1 && pcm.getShort(22).toInt() == 1)
            check(pcm.getInt(24) == SpeechSegments.RATE && pcm.getShort(34).toInt() == 16)
            check(wave.decodeToString(36, 40) == "data" && pcm.getInt(40) == wave.size - 44)
            pcm.position(44)
            // In the interruption test stop just before the silence detector finalizes
            // the last segment. No action on the pause or done buttons flushes it.
            val length = if (interrupted && name == "ru.wav") SpeechSegments.RATE * 44 / 10 else pcm.remaining() / 2
            return VoiceInput.Fixture(ShortArray(length) { pcm.short })
        }
        val first = clip("ru.wav")
        val second = clip("en.wav")
        val prefix = "До записи. "
        val suffix = " После записи."
        val expected = listOf("сегодня", "хорошая", "погода", "давай", "пойдем", "гулять")
        fun words(value: String): List<String> {
            assertTrue(value.startsWith(prefix) && value.endsWith(suffix))
            return Regex("\\p{L}+").findAll(value.removePrefix(prefix).removeSuffix(suffix)
                .lowercase().replace('ё', 'е')).map { it.value }.toList()
        }
        withKeyboard { activity, other, field, keys ->
            val ime = keys.context as LadIme
            val settings = mapOf(
                "voiceDelivery" to if (panel) "panel" else "inline", "streaming" to "true",
                "punctuation" to "auto", "spaces" to "true", "voiceStyle" to "normal",
                "voiceCommands" to "false", "post" to "false", "removeFillers" to "false",
                "neuralCleanup" to "false", "learn" to "false"
            )
            val previous = settings.keys.associateWith { Store.string(it) }
            var mutations = 0
            val monitor = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { mutations++ }
                override fun afterTextChanged(s: Editable?) = Unit
            }
            fun button(name: String) = keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                it.isShown && it.isClickable && it.text.toString() == name
            }
            fun enter(target: EditText) {
                focus(activity, target)
                await("active identified editor") {
                    ime.currentInputEditorInfo?.takeIf {
                        it.fieldId == target.id && Field.read(it).learn && target.hasFocus() &&
                            ime.currentInputConnection?.getTextBeforeCursor(1030, 0)?.toString() ==
                            target.text.substring(0, target.selectionStart)
                    }
                }
                instrumentation.waitForIdleSync()
            }
            try {
                main {
                    for ((name, value) in settings) if (previous[name] != value) Store.set(name, value)
                    // Trainer normally opts out of retaining drafts. Only the synthetic fields
                    // created for this test opt in, and both have the same editor type.
                    for (target in listOf(field, other)) {
                        target.id = View.generateViewId()
                        target.imeOptions = EditorInfo.IME_ACTION_NONE
                    }
                    field.setText(prefix + suffix)
                    field.setSelection(prefix.length)
                    field.addTextChangedListener(monitor)
                    VoiceInput.testAudio = first
                }
                enter(field)
                main {
                    assertTrue(keys.rootView.tree().first { it.isShown && it.contentDescription == "Диктовка" }.performClick())
                    assertTrue(first.started)
                    checkScreenFlag(keys, true)
                }
                await("first clip delivered") { Unit.takeIf { first.delivered == first.samples.size } }
                var unfinished = ""
                val oldResume = if (interrupted) {
                    Engines.worker.submit {}.get(30, java.util.concurrent.TimeUnit.SECONDS)
                    instrumentation.waitForIdleSync()
                    unfinished = await("pending note in IME panel") {
                        keys.rootView.tree().filterIsInstance<TextView>().firstOrNull {
                            it.isShown && it.text.contains("сегодня", true)
                        }?.text?.toString()
                    }
                    null
                } else {
                    main { assertTrue(requireNotNull(button("Пауза")).performClick()); assertTrue(first.finished) }
                    await("paused dictation", 25_000) { button("Продолжить") }
                }
                val held = main {
                    checkScreenFlag(keys, interrupted)
                    val content = field.text.toString()
                    assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
                    if (panel) {
                        assertEquals(prefix + suffix, content)
                        assertEquals(0, mutations)
                    } else assertEquals(expected, words(content))
                    // An identical surrounding string in another editor must not identify this one.
                    other.setText(content)
                    other.setSelection(field.selectionStart)
                    VoiceInput.testAudio = second
                    content
                }
                enter(other)
                main {
                    checkScreenFlag(keys, false)
                    assertNull(button("Продолжить"))
                    oldResume?.performClick()
                    assertFalse(second.started)
                    assertEquals(held, other.text.toString())
                }
                enter(field)
                val resume = await("resume only in the original editor") { button("Продолжить") }
                if (interrupted) {
                    main {
                        assertFalse(first.finished)
                        assertEquals(0, mutations)
                        assertTrue(requireNotNull(button("Готово")).performClick())
                    }
                    await("finish interrupted note once") {
                        Unit.takeIf { field.text.toString() == prefix + unfinished + suffix }
                    }
                    main {
                        assertFalse(second.started)
                        assertEquals(1, mutations)
                        assertEquals(held, other.text.toString())
                        assertNull(button("Продолжить"))
                        checkScreenFlag(keys, false)
                    }
                    return@withKeyboard
                }
                main {
                    assertTrue(resume.performClick())
                    assertTrue(second.started)
                    assertEquals(held, field.text.toString())
                    checkScreenFlag(keys, true)
                }
                await("second clip delivered") { Unit.takeIf { second.delivered == second.samples.size } }
                main {
                    if (panel) assertEquals(0, mutations)
                    assertTrue(requireNotNull(button("Готово")).performClick())
                    assertTrue(second.finished)
                }
                await("finish resumed dictation", 25_000) {
                    Unit.takeIf { button("Готово") == null && field.text.toString() != held &&
                        BaseInputConnection.getComposingSpanStart(field.text) == -1 }
                }
                instrumentation.waitForIdleSync()
                main {
                    val result = words(field.text.toString())
                    assertEquals(expected, result.take(expected.size))
                    // Neither clip contains a repeated word. Require distinct content from
                    // both, without pinning the decoder to one English punctuation choice.
                    val tail = result.drop(expected.size)
                    assertTrue("Missing second clip", "weather" in tail && "walk" in tail)
                    assertEquals(result.distinct(), result)
                    if (panel) assertEquals("There must be exactly one note insertion", 1, mutations)
                    assertEquals(held, other.text.toString())
                    assertEquals(field.length() - suffix.length, field.selectionStart)
                    assertNull(button("Продолжить"))
                    checkScreenFlag(keys, false)
                }
            } finally {
                main {
                    field.removeTextChangedListener(monitor)
                    VoiceInput.testAudio = null
                    for ((name, value) in previous)
                        if (Store.string(name) != value) Store.set(name, value.ifEmpty { null })
                }
            }
        }
    }

    @Test fun notesShownInPanelOnlyAndCommittedOnceOnDone() {
        val data = instrumentation.context.assets.open("ru.wav").use { it.readBytes() }
        val pcm = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        pcm.position(44)
        val fixture = VoiceInput.Fixture(ShortArray(pcm.remaining() / 2) { pcm.short })
        withKeyboard { _, field, _, keys ->
            val previous = Store.string("voiceDelivery")
            try {
                fun label(name: String) = keys.rootView.tree().filterIsInstance<TextView>()
                    .firstOrNull { it.isShown && it.text.toString() == name }
                main {
                    Store.set("voiceDelivery", "panel")
                    VoiceInput.testAudio = fixture
                    checkScreenFlag(keys, false)
                    keys.rootView.tree().first { it.isShown && it.contentDescription == "Диктовка" }.performClick()
                    assertTrue(fixture.started)
                    checkScreenFlag(keys, true)
                }
                await("streaming preview in notes mode") {
                    keys.rootView.tree().filterIsInstance<TextView>()
                        .firstOrNull { it.isShown && it.text.contains("сегодня", true) }
                }
                await("audio in panel") { fixture.delivered.takeIf { it == fixture.samples.size } }
                main {
                    assertTrue(field.text.isEmpty())
                    assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
                    assertTrue(requireNotNull(label("Готово")).performClick())
                }
                val result = await("final note") { field.text.toString().takeIf { it.isNotEmpty() && label("Готово") == null } }
                main { checkScreenFlag(keys, false) }
                assertEquals(listOf("сегодня", "хорошая", "погода", "давай", "пойдем", "гулять"),
                    Regex("\\p{L}+").findAll(result.lowercase().replace('ё', 'е')).map { it.value }.toList())
            } finally {
                main { VoiceInput.testAudio = null; Store.set("voiceDelivery", previous.ifEmpty { null }) }
            }
        }
    }

    @Test fun dictationShowsDraftInPanelAndTrainerBeforeDone() {
        val wav = instrumentation.context.assets.open("ru.wav").use { it.readBytes() }
        val pcm = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        check(pcm.getShort(20).toInt() == 1 && pcm.getShort(22).toInt() == 1)
        check(pcm.getInt(24) == SpeechSegments.RATE && pcm.getShort(34).toInt() == 16)
        check(wav.decodeToString(36, 40) == "data" && pcm.getInt(40) == wav.size - 44)
        pcm.position(44)
        // Speech ends near 4.14 s. Trim only trailing silence so Done, not VAD,
        // flushes the last syllables and commits the composing region.
        val fixture = VoiceInput.Fixture(ShortArray(SpeechSegments.RATE * 44 / 10) { pcm.short })
        main { VoiceInput.testAudio = fixture }
        try {
            withKeyboard { _, field, other, keys ->
                fun View.visible() = isShown && getGlobalVisibleRect(Rect())
                fun label(text: String) = keys.rootView.tree().filterIsInstance<TextView>()
                    .firstOrNull { it.visible() && it.text.toString() == text }
                fun preview(): String? {
                    val value = field.text.toString()
                    return value.takeIf {
                        it.isNotBlank() && field.visible() && label(it) != null &&
                            BaseInputConnection.getComposingSpanStart(field.text) == 0 &&
                            BaseInputConnection.getComposingSpanEnd(field.text) == it.length
                    }
                }
                val mic = await("dictation button") {
                    keys.rootView.tree().firstOrNull {
                        it.contentDescription?.toString() == "Диктовка" && it.isClickable && it.visible()
                    }
                }
                val start = main {
                    assertEquals(0, field.length())
                    assertSame(fixture, VoiceInput.testAudio)
                    assertTrue("Streaming must be enabled", Store.bool("streaming"))
                    checkScreenFlag(keys, false)
                    val now = SystemClock.uptimeMillis()
                    assertTrue(mic.performClick())
                    assertTrue("The IME did not start the synthetic input", fixture.started)
                    checkScreenFlag(keys, true)
                    now
                }
                val first = await("same composing text in panel and Trainer") { preview() }
                val firstMs = SystemClock.uptimeMillis() - start
                assertTrue("No early in-field draft", firstMs < 4400)
                val next = await("a changed preview in both views") { preview()?.takeIf { it != first } }
                await("end of synthetic speech") { fixture.delivered.takeIf { it == fixture.samples.size } }
                main {
                    assertNotNull("Phrase must still be composing before Done", preview())
                    assertFalse(fixture.finished)
                    checkScreenFlag(keys, true)
                    assertTrue(requireNotNull(label("Готово")).performClick())
                    assertTrue("Done did not flush input", fixture.finished)
                }
                val result = await("one committed phrase after Done") {
                    field.text.toString().takeIf {
                        it.isNotBlank() && label("Готово") == null &&
                            BaseInputConnection.getComposingSpanStart(field.text) == -1
                    }
                }
                main { checkScreenFlag(keys, false) }
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                        "\nLAD_IME firstMs=$firstMs first=«$first» next=«$next» final=«$result»\n")
                })
                val words = Regex("\\p{L}+").findAll(result.lowercase().replace('ё', 'е'))
                    .map { it.value }.toList()
                assertEquals(listOf("сегодня", "хорошая", "погода", "давай", "пойдем", "гулять"), words)
                instrumentation.waitForIdleSync()
                main {
                    assertEquals(result, field.text.toString())
                    assertEquals(result.length, field.selectionStart)
                    assertEquals(result.length, field.selectionEnd)
                    assertEquals(0, other.length())
                }

                // A second tap in the same editor should reuse only weights. It must not
                // inherit tokens, cached audio or the first sentence's composing region.
                val again = VoiceInput.Fixture(fixture.samples.copyOf())
                val startAgain = main {
                    VoiceInput.testAudio = again
                    val button = keys.rootView.tree().first {
                        it.contentDescription?.toString() == "Диктовка" && it.isClickable && it.visible()
                    }
                    val now = SystemClock.uptimeMillis()
                    assertTrue(button.performClick())
                    assertTrue(again.started)
                    checkScreenFlag(keys, true)
                    now
                }
                val repeated = await("a second, independent composing range") {
                    val text = field.text.toString()
                    text.takeIf {
                        it.startsWith(result + " Сегодня") &&
                            BaseInputConnection.getComposingSpanStart(field.text) == result.length
                    }
                }
                val repeatMs = SystemClock.uptimeMillis() - startAgain
                main {
                    assertTrue(requireNotNull(label("Отменить")).performClick())
                    checkScreenFlag(keys, false)
                }
                await("the original committed text after cancelling only the second draft") {
                    field.text.toString().takeIf {
                        it == result && label("Отменить") == null &&
                            BaseInputConnection.getComposingSpanStart(field.text) == -1
                    }
                }
                Engines.worker.submit {}.get(30, java.util.concurrent.TimeUnit.SECONDS)
                main { assertEquals(result, field.text.toString()) }
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                        "\nLAD_REPEAT firstMs=$repeatMs draft=«$repeated» previousPreserved=true\n")
                })
            }
        } finally {
            main { VoiceInput.testAudio = null }
        }
    }

    @Test fun passwordFieldForcesPrivateModeAndStillAcceptsDirectKeys() = withKeyboard { activity, plain, password, view ->
        // Only the training screen in this test receives a password field. No real credentials are used.
        main { password.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        focus(activity, password)
        await("protected keyboard") {
            view.rootView.tree().filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Защищённое поле" }
        }
        main {
            val top = view.rootView.tree().filterIsInstance<TextView>().toList()
            assertFalse(top.any { it.contentDescription?.toString() in listOf("Диктовка", "Редактор", "Эмодзи") })
            val indicator = top.first { it.text.toString().startsWith("Приватно") }
            indicator.performClick()
            val button = requireNotNull(key(view) { it.equals("е", true) || it.equals("e", true) })
            assertTrue(button.isPassword)
            assertFalse(button.isLongClickable)
            touch(view, button)
        }
        await("single protected input") { password.length().takeIf { it > 0 } }
        main {
            assertEquals(1, password.length())
            assertEquals(0, plain.length())
            assertTrue(view.rootView.tree().filterIsInstance<TextView>().any { it.text.toString() == "Защищённое поле" })
        }
    }
}
