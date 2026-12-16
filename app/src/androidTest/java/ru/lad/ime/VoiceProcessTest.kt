package ru.lad.ime

import android.app.ActivityManager
import android.app.Application
import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Opt in with -e ladKillProbe true. Never target a real device or another app's process. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class VoiceProcessTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun samples(): FloatArray {
        val wav = instrumentation.context.assets.open("ru.wav").use { it.readBytes() }
        val pcm = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        check(wav.decodeToString(36, 40) == "data" && pcm.getInt(40) == wav.size - 44)
        check(pcm.getShort(20).toInt() == 1 && pcm.getShort(22).toInt() == 1)
        check(pcm.getInt(24) == SpeechSegments.RATE && pcm.getShort(34).toInt() == 16)
        pcm.position(44)
        return FloatArray(pcm.remaining() / 2) { pcm.short / 32768f }
    }

    @Test fun speechProcessDeathFallsBackWithoutLosingTheUtterance() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ladKillProbe") == "true")
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") && "x86_64" in Build.SUPPORTED_ABIS)
        check(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(context.packageName == "ru.lad.ime" && Application.getProcessName() == "ru.lad.ime")
        check(context.applicationInfo.uid == Process.myUid())
        assertTrue("Import the GigaAM CTC model and tokens before running the probe", Models.ready("giga"))

        val manager = checkNotNull(context.getSystemService(ActivityManager::class.java))
        val parent = Process.myPid()
        val audio = samples()
        val done = CountDownLatch(1)
        val events = mutableListOf<String>()
        val finals = mutableListOf<String>()
        val live = main {
            LiveSpeech(context, streaming = true, raw = false, fallback = "giga", lang = "auto",
                onFallback = { events += "fallback" },
                onText = { text, final, overlap ->
                    events += if (final && !overlap) "final" else "unexpected update"
                    if (final) finals += text
                },
                onError = { events += "error $it"; done.countDown() },
                onDone = { events += "done"; done.countDown() })
        }
        try {
            // A startup failure must not masquerade as recovery from a dead worker.
            Engines.worker.submit {}.get(45, TimeUnit.SECONDS)
            main { assertTrue("Unexpected startup callbacks $events", events.isEmpty()) }
            val child = checkNotNull(manager.runningAppProcesses).single {
                it.processName == "ru.lad.ime:speech" && it.uid == Process.myUid()
            }
            check(child.pid > 0 && child.pid != Process.myPid())
            Process.killProcess(child.pid)
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (checkNotNull(manager.runningAppProcesses).any { it.pid == child.pid }) {
                check(SystemClock.elapsedRealtime() < deadline) { "Original speech process is still running" }
                SystemClock.sleep(50)
            }
            main {
                live.complete(audio, false)
                live.finish()
            }
            assertTrue("Timeout waiting for GigaAM recovery", done.await(45, TimeUnit.SECONDS))
            Engines.worker.submit {}.get(30, TimeUnit.SECONDS)
            main {
                assertEquals(parent, Process.myPid())
                assertEquals("ru.lad.ime", Application.getProcessName())
                assertEquals(listOf("fallback", "final", "done"), events)
                val words = Regex("\\p{L}+").findAll(finals.single().lowercase().replace('ё', 'е'))
                    .map { it.value }.toList()
                assertEquals(listOf("сегодня", "хорошая", "погода", "давай", "пойдем", "гулять"), words)
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                    "\nLAD_PROCESS childExited=true mainSurvived=true fallback=giga finalWords=6\n")
            })
        } finally {
            main { live.close() }
            Engines.worker.submit { Engines.unload() }.get(30, TimeUnit.SECONDS)
            audio.fill(0f)
        }
    }
}
