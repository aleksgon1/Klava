package ru.lad.ime

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Real service bindings, no microphone, audio or artificial decoding during warm-up. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class SpeechWarmupTest {
    @Test fun streaming() = checkReuse("stream")

    @Test fun batchGiga() {
        assumeTrue(Models.ready("giga"))
        checkReuse("giga")
    }

    private fun checkReuse(model: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        Engines.worker.submit {
            Engines.unload()
            try {
                val streaming = model == "stream"
                val start = SystemClock.elapsedRealtime()
                assertTrue(Engines.prepareSpeech(context, streaming, false, "giga"))
                val ready = SystemClock.elapsedRealtime()
                val first = Engines.openSpeech(context, model)
                val acquired = SystemClock.elapsedRealtime()
                try {
                    assertTrue(first.alive)
                } finally {
                    Engines.releaseSpeech(first, reuse = true)
                }
                assertTrue(Engines.prepareSpeech(context, streaming, false, "giga"))
                val second = Engines.openSpeech(context, model)
                try {
                    assertSame("Reopened instead of reusing ${model}", first, second)
                } finally {
                    Engines.releaseSpeech(second, reuse = true)
                }
                assertTrue(first.alive)
                Engines.unload()
                assertFalse("Decoder still bound after unload", first.alive)
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                        "\nKLAVDIA_ASR_OK model=$model warmupMs=${ready - start} " +
                            "acquireMs=${acquired - ready} reused=true unbound=true\n")
                })
            } finally {
                Engines.unload()
            }
        }.get(60, TimeUnit.SECONDS)
    }
}
