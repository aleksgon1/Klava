package ru.lad.ime

import android.Manifest
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Only opt in with -e ladNoAudioEmulator true on an x86_64 AVD launched with -no-audio. */
@RunWith(AndroidJUnit4::class)
class CaptureProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun <T> main(action: () -> T): T {
        val task = FutureTask<T> { action() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            if (condition()) return true
            SystemClock.sleep(20)
        } while (SystemClock.elapsedRealtime() < deadline)
        return condition()
    }

    @Test fun realCaptureStartsAndReleasesOnSilentEmulator() {
        // The host command line is not visible to Android. The instrumentation
        // argument is the runner's explicit confirmation that host audio is off.
        assumeTrue(InstrumentationRegistry.getArguments().getString("ladNoAudioEmulator") == "true")
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") && "x86_64" in Build.SUPPORTED_ABIS)
        val context = instrumentation.targetContext
        assertEquals("Grant RECORD_AUDIO on the silent AVD first", PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        val trainer = instrumentation.startActivitySync(Intent(context, Trainer::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
        try {
            assertTrue("Trainer must be foreground", await(5000) { main { trainer.hasWindowFocus() } })
            assertTrue("Expected an idle emulator", audio.activeRecordingConfigurations.isEmpty())
            val terminal = CountDownLatch(1)
            var doneCount = 0
            var failure: String? = null
            var unexpectedSpeech = false
            fun discard(samples: FloatArray) {
                samples.fill(0f)
                unexpectedSpeech = true
            }
            val capture = main {
                Capture(trainer, ::discard, { samples, _ -> discard(samples) },
                    done = { doneCount++; terminal.countDown() },
                    error = { failure = it; terminal.countDown() })
            }
            try {
                val start = SystemClock.elapsedRealtime()
                main { capture.start() }
                val active = await(3000) {
                    terminal.count == 0L || audio.activeRecordingConfigurations.isNotEmpty()
                } && terminal.count > 0L
                val opened = SystemClock.elapsedRealtime()
                // Let the real reader run through multiple device checks. Stop
                // well before Capture's timeout on an input returning no data.
                val stayedActive = active && !terminal.await(450, TimeUnit.MILLISECONDS) &&
                    audio.activeRecordingConfigurations.isNotEmpty()
                val stopping = SystemClock.elapsedRealtime()
                main { capture.finish() }
                assertTrue("Capture did not stop", terminal.await(5, TimeUnit.SECONDS))
                val released = await(2000) { audio.activeRecordingConfigurations.isEmpty() }
                val end = SystemClock.elapsedRealtime()
                instrumentation.waitForIdleSync()
                instrumentation.sendStatus(2, Bundle().apply {
                    putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                        "\nLAD_CAPTURE active=$active sustained=$stayedActive done=$doneCount released=$released " +
                            "startMs=${opened - start} stopMs=${end - stopping}\n")
                })
                assertNull("Virtual AudioRecord returned an error", failure)
                assertTrue("AudioRecord never became active", active)
                assertTrue("AudioRecord stopped before finish()", stayedActive)
                assertEquals("Expected exactly one normal completion", 1, doneCount)
                assertTrue("AudioRecord remained active", released)
                assertTrue("Silent AVD must not trigger speech detection", !unexpectedSpeech)
            } finally {
                main { capture.cancel() }
            }
        } finally {
            main { trainer.finish() }
            instrumentation.waitForIdleSync()
        }
    }
}
