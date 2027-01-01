package ru.lad.ime

import android.app.ActivityManager
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No microphone or editor access. Run only when the optional pinned GGUF is present. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class DictationEditorTest {
    @Test fun realQwenUsesDedicatedProcessAndKeepsNegationAndTime() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = Models.get("qwen")
        assumeTrue("Import ${model.file} to run this test", model.path.isFile)
        assertTrue("Wrong Qwen model", Models.verify(model))

        val editor = DictationEditor(context)
        try {
            val start = SystemClock.elapsedRealtime()
            assertTrue("Could not open the editor service", editor.warmup())
            val ready = SystemClock.elapsedRealtime()
            val manager = checkNotNull(context.getSystemService(ActivityManager::class.java))
            assertTrue("Qwen must run outside the IME and speech processes",
                manager.runningAppProcesses.orEmpty().any {
                    it.uid == Process.myUid() && it.pid != Process.myPid() &&
                        it.processName == context.packageName + ":dictation_editor"
                })

            var calls = 0
            val text = "Собственно говоря, я не могу в 15:30."
            val result = Concise.revise(text) { prompt, limit ->
                calls++
                editor.generate(prompt, limit).also {
                    // Diagnostics for this fixed, synthetic example only.
                    val decision = it.take(32).replace(Regex("\\s+"), " ")
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                            "\nKLAVDIA_QWEN_SAMPLE reply=«$decision»\n")
                    })
                    assertTrue("Qwen returned no complete answer", it.isNotBlank())
                }
            }
            assertEquals(1, calls)
            val concise = "Я не могу в 15:30."
            assertEquals(concise, result)
            val finished = SystemClock.elapsedRealtime()
            instrumentation.runOnMainSync { editor.cancel() }
            assertFalse(editor.warmup())
            assertEquals("", editor.generate("cancelled", 16))
            instrumentation.sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                    "\nKLAVDIA_QWEN_OK warmupMs=${ready - start} inferenceMs=${finished - ready} " +
                        "shortened=${result == concise}\n")
            })
        } finally {
            editor.close()
        }
    }
}
