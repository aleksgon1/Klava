package ru.lad.ime

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Only bundled, synthetic WAVs and a constant sentence may reach the test report. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class ModelProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val models = instrumentation.targetContext.noBackupFilesDir.resolve("models")
    private val references = linkedMapOf(
        "ru" to "Сегодня хорошая погода, давай пойдём гулять.",
        "en" to "The weather is nice today. Let us go for a walk."
    )

    private fun requireModels(vararg files: String) {
        for (name in files) {
            val file = models.resolve(name)
            assumeTrue("Missing model file $name", file.isFile && file.length() > 0)
        }
    }

    private fun report(message: String) {
        instrumentation.sendStatus(2, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nLAD_PROBE $message\n")
        })
    }

    private fun samples(lang: String): FloatArray {
        val wav = instrumentation.context.assets.open("$lang.wav").use { it.readBytes() }
        val data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        // Fixed canonical 44-byte header, specific to these two test assets.
        check(wav.size > 44 && wav.decodeToString(0, 4) == "RIFF")
        check(wav.decodeToString(8, 16) == "WAVEfmt " && data.getInt(16) == 16)
        check(data.getShort(20).toInt() == 1 && data.getShort(22).toInt() == 1)
        check(data.getInt(24) == 16000 && data.getShort(34).toInt() == 16)
        check(wav.decodeToString(36, 40) == "data" && data.getInt(40) == wav.size - 44)
        data.position(44)
        return FloatArray(data.remaining() / 2) { data.short / 32768f }
    }

    private fun words(text: String) = Regex("[\\p{L}\\p{M}\\p{N}]+")
        .findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()

    private fun wer(reference: String, hypothesis: String): String {
        val expected = words(reference)
        val actual = words(hypothesis)
        var last = IntArray(actual.size + 1) { it }
        for (i in expected.indices) {
            val row = IntArray(actual.size + 1)
            row[0] = i + 1
            for (j in actual.indices) {
                row[j + 1] = minOf(
                    last[j + 1] + 1,
                    row[j] + 1,
                    last[j] + if (expected[i] == actual[j]) 0 else 1
                )
            }
            last = row
        }
        return String.format(
            Locale.ROOT, "%.2f%% (%d/%d)", 100.0 * last.last() / expected.size,
            last.last(), expected.size
        )
    }

    private fun recognize(engine: String) {
        Engines.unload()
        val failed = mutableListOf<String>()
        for ((lang, reference) in references) {
            val signal = samples(lang)
            val phase = if (lang == "ru") "first" else "second"
            val start = SystemClock.elapsedRealtime()
            val result = Engines.transcribe(signal, engine, lang)
            val ms = SystemClock.elapsedRealtime() - start
            signal.fill(0f)
            report("engine=$engine lang=$lang call=$phase ms=$ms wer=${wer(reference, result)} " +
                "reference=«$reference» result=«$result»")
            if (result.isBlank()) failed += lang
        }
        val silence = Engines.transcribe(FloatArray(16000), engine, "ru")
        report("engine=$engine silenceEmpty=${silence.isBlank()}")
        assertEquals("Silence must never insert text", "", silence.trim())
        assertTrue("Empty transcription for $engine $failed", failed.isEmpty())
    }

    @Test fun whisper() {
        requireModels("ggml-small-q5_1.bin")
        recognize("whisper")
    }

    @Test fun giga() {
        requireModels("model.int8.onnx", "tokens.txt")
        recognize("giga")
    }

    @Test fun qwen() {
        requireModels("Qwen3-1.7B-Q4_K_M.gguf")
        Engines.unload()
        val input = "мы договорились что созвонимся в 15:30"
        val expected = "Мы договорились, что созвонимся в 15:30"
        val prompt = Revision.prompt(input)
        val start = SystemClock.elapsedRealtime()
        val raw = Engines.generate(prompt)
        val result = Engines.corrected(raw,emptySet())
        report("engine=qwen raw=«$raw»")
        val ms = SystemClock.elapsedRealtime() - start
        val safe = result.isNotBlank() && Revision.safe(input, result)
        val exact = result.trim().removeSuffix(".") == expected
        report("engine=qwen lang=ru call=first ms=$ms safe=$safe matches=$exact " +
            "reference=«$expected» result=«$result»")
        assertTrue("The editor must preserve the time and all other protected spans", safe)
        assertTrue("Expected corrected capitalization and comma", exact)
    }

    @After fun release() {
        Engines.unload()
    }
}
