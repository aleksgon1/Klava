package ru.lad.ime

import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** No microphone or editor access. Only the bundled synthetic clips reach the report. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class StreamingProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private companion object {
        const val RATE = 16_000
        const val FRAME = RATE * 160 / 1000
    }

    private data class Partial(val wallMs: Long, val audioMs: Long, val text: String)

    private fun report(message: String) {
        instrumentation.sendStatus(2, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nLAD_STREAM $message\n")
        })
    }

    private fun memory() = "pssKiB=${Debug.getPss()} " +
        "nativeAllocatedKiB=${Debug.getNativeHeapAllocatedSize() / 1024}"

    private fun samples(lang: String): FloatArray {
        val wav = instrumentation.context.assets.open("$lang.wav").use { it.readBytes() }
        val data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        // These fixtures are canonical WAVs with a 44-byte PCM header.
        check(wav.decodeToString(0, 4) == "RIFF" && wav.decodeToString(8, 16) == "WAVEfmt ")
        check(data.getInt(16) == 16 && data.getShort(20).toInt() == 1)
        check(data.getShort(22).toInt() == 1 && data.getInt(24) == RATE)
        check(data.getShort(34).toInt() == 16 && wav.decodeToString(36, 40) == "data")
        check(data.getInt(40) == wav.size - 44)
        data.position(44)
        return FloatArray(data.remaining() / 2) { data.short / 32768f }
    }

    private fun probe(
        recognizer: StreamRnnt, signal: FloatArray, label: String, start: Long,
        failures: MutableList<String>
    ) {
        val duration = signal.size * 1000L / RATE
        val changes = mutableListOf<Partial>()
        var previous = ""
        for (offset in signal.indices step FRAME) {
            val end = minOf(offset + FRAME, signal.size)
            val audioMs = end * 1000L / RATE
            // Each block becomes available at its end. A slow decoder catches up
            // without sleeping another 160 ms or dropping any buffered samples.
            val waitMs = start + audioMs - SystemClock.elapsedRealtime()
            if (waitMs > 0) SystemClock.sleep(waitMs)
            val text = recognizer.accept(signal.copyOfRange(offset, end))
            val wallMs = SystemClock.elapsedRealtime() - start
            if (text != previous) {
                changes += Partial(wallMs, audioMs, text)
                previous = text
            }
        }
        val finishStart = SystemClock.elapsedRealtime()
        val final = recognizer.finish()
        val done = SystemClock.elapsedRealtime()
        val stable = recognizer.finish() == final

        // Keep instrumentation IPC and process memory sampling off the timed path.
        val partials = changes.filter { it.text.isNotBlank() }
        val early = partials.filter { it.wallMs <= duration - 640 }.distinctBy { it.text }
        for (change in changes) {
            report("$label atMs=${change.wallMs} audioMs=${change.audioMs} " +
                "lagMs=${change.wallMs - change.audioMs} partial=«${change.text}»")
        }
        report("$label durationMs=$duration firstMs=${partials.firstOrNull()?.wallMs} " +
            "updates=${partials.size} early=${early.size} finalMs=${done - start} " +
            "afterEndMs=${done - start - duration} finishMs=${done - finishStart} " +
            "stableFinish=$stable final=«$final» ${memory()}")

        if (early.size < 2) failures += "$label needs two updates at least 640 ms before end"
        if (final.isBlank()) failures += "$label empty final"
        if (!stable) failures += "$label repeated finish changed the result"
        // Neither fixture repeats a word. Catch duplicated snippets as well as a
        // complete partial accidentally appended a second time while flushing.
        val words = Regex("\\p{L}+").findAll(final.lowercase()).map { it.value }.toList()
        if (words.distinct().size != words.size) failures += "$label repeated final words"
    }

    private fun exercise(raw: Boolean) {
        val mode = if (raw) "raw" else "auto"
        val ru = samples("ru")
        val en = if (raw) null else samples("en")
        val failures = mutableListOf<String>()
        report("mode=$mode beforeLoad ${memory()}")
        val start = SystemClock.elapsedRealtime()
        StreamRnnt(instrumentation.targetContext, raw).use { recognizer ->
            val loadMs = SystemClock.elapsedRealtime() - start
            probe(recognizer, ru, "mode=$mode lang=ru", start, failures)
            report("mode=$mode loadMs=$loadMs")
            if (en != null) {
                recognizer.reset()
                probe(recognizer, en, "mode=$mode lang=en", SystemClock.elapsedRealtime(), failures)
            }
            // Cancel an active, unfinished utterance. A completed utterance could
            // have cleared its own state and hidden a broken reset().
            recognizer.reset()
            var hadSpeech = false
            for (offset in 0 until 20 * FRAME step FRAME) {
                val text = recognizer.accept(ru.copyOfRange(offset, offset + FRAME))
                if (text.isNotBlank()) hadSpeech = true
            }
            recognizer.reset()
            val silence = FloatArray(FRAME)
            var empty = true
            repeat(16) {
                if (recognizer.accept(silence).isNotBlank()) empty = false
            }
            if (recognizer.finish().isNotBlank()) empty = false
            report("mode=$mode speechBeforeReset=$hadSpeech silenceAfterResetEmpty=$empty")
            if (!hadSpeech) failures += "$mode no speech before reset"
            if (!empty) failures += "$mode speech leaked into silence after reset"
        }
        report("mode=$mode afterClose ${memory()}")
        assertTrue(failures.joinToString(), failures.isEmpty())
    }

    @Test fun automatic() = exercise(raw = false)
    @Test fun rawRussian() = exercise(raw = true)
}
