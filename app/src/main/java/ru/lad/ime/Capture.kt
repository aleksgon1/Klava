package ru.lad.ime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Main-thread controls and callbacks. Acquisition and segmentation stay on a single worker.
 * The consumer owns a delivered clip and can clear it as soon as inference has finished.
 */
class Capture(
    context: Context,
    private val partial: (FloatArray) -> Unit,
    private val `final`: (FloatArray, Boolean) -> Unit,
    private val done: () -> Unit,
    private val error: (String) -> Unit
) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var active: Session? = null
    private enum class Mode { LIVE, FINISH, CANCEL, FAILED }
    private class Failure(val reason: String) : Exception()

    fun start() {
        cancel()
        val session = Session()
        active = session
        Thread(session, "Lad-capture").start()
    }

    fun finish() {
        active?.stop(Mode.FINISH)
    }

    fun cancel() {
        val previous = active
        active = null
        previous?.stop(Mode.CANCEL)
    }

    private inner class Session : Runnable {
        @Volatile private var mode = Mode.LIVE
        private var recorder: AudioRecord? = null
        private var routedId: Int? = null

        // Opening a recorder can take time. startRecording and stop share a lock so that even a
        // cancellation during construction cannot start the microphone after the IME was hidden.
        private fun open() {
            if (mode != Mode.LIVE) return
            if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException()
            }
            if (audio?.isMicrophoneMute == true) throw Failure("Микрофон отключён в системе")
            val channel = AudioFormat.CHANNEL_IN_MONO
            val pcm = AudioFormat.ENCODING_PCM_16BIT
            val min = AudioRecord.getMinBufferSize(SpeechSegments.RATE, channel, pcm)
            if (min <= 0) throw Failure("Микрофон не поддерживает запись 16 кГц")
            val format = AudioFormat.Builder().setEncoding(pcm).setChannelMask(channel)
                .setSampleRate(SpeechSegments.RATE).build()
            val device = AudioRecord.Builder().setContext(app)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setPrivacySensitive(true).setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(min, SpeechSegments.FRAME * 20)).build()
            synchronized(this) {
                if (mode != Mode.LIVE) {
                    device.release()
                    return
                }
                recorder = device
                if (device.state != AudioRecord.STATE_INITIALIZED) throw Failure("Микрофон недоступен")
                device.startRecording()
                if (device.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw Failure("Микрофон занят или доступ к нему отключён")
                }
            }
        }

        @Synchronized fun stop(reason: Mode) {
            if (mode == Mode.LIVE || reason == Mode.CANCEL) mode = reason
            val device = recorder ?: return
            recorder = null
            try {
                device.stop()
            } catch (_: RuntimeException) {
                // The device or permission may already be gone.
            } finally {
                try { device.release() } catch (_: RuntimeException) { }
            }
        }

        @Synchronized private fun read(samples: ShortArray, checkDevice: Boolean): Int {
            val device = recorder ?: return 0
            if (checkDevice) {
                if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    throw SecurityException()
                }
                if (audio?.isMicrophoneMute == true) throw Failure("Микрофон отключён в системе")
                if (device.activeRecordingConfiguration?.isClientSilenced == true) {
                    throw Failure("Микрофон занят или доступ к нему отключён")
                }
                val route = device.routedDevice?.id
                if (device.recordingState != AudioRecord.RECORDSTATE_RECORDING ||
                    (routedId != null && route != routedId)) {
                    throw Failure("Аудиоустройство изменилось. Запустите диктовку снова")
                }
                routedId = route
            }
            return device.read(samples, 0, samples.size, AudioRecord.READ_NON_BLOCKING)
        }

        private fun deliver(clip: FloatArray, isFinal: Boolean, overlap: Boolean) {
            main.post {
                when {
                    active !== this || mode == Mode.CANCEL || mode == Mode.FAILED -> clip.fill(0f)
                    isFinal -> `final`(clip, overlap)
                    else -> partial(clip) // FINISH must drain queued audio in order.
                }
            }
        }

        private fun pump() {
            val buffer = ShortArray(SpeechSegments.FRAME)
            val segments = SpeechSegments(
                partial = { deliver(it, false, false) },
                complete = { clip, overlap -> deliver(clip, true, overlap) }
            )
            try {
                open()
                var lastData = SystemClock.elapsedRealtime()
                var checkAt = lastData
                while (mode == Mode.LIVE) {
                    val now = SystemClock.elapsedRealtime()
                    val n = read(buffer, now >= checkAt)
                    if (now >= checkAt) checkAt = now + 200
                    when {
                        n > 0 -> {
                            lastData = now
                            segments.accept(buffer, n)
                        }
                        n == AudioRecord.ERROR_DEAD_OBJECT -> throw Failure("Микрофон отключён")
                        n < 0 -> throw Failure("Ошибка чтения с микрофона")
                        now - lastData > 1500 -> throw Failure("Микрофон не передаёт звук")
                        else -> SystemClock.sleep(5)
                    }
                }
                if (mode == Mode.FINISH) segments.finish()
            } finally {
                buffer.fill(0)
                segments.clear()
            }
        }

        override fun run() {
            val problem = try {
                pump()
                null
            } catch (e: Failure) {
                e.reason
            } catch (_: SecurityException) {
                "Нет доступа к микрофону. Проверьте разрешение в настройках"
            } catch (_: RuntimeException) {
                "Не удалось записать звук. Проверьте, свободен ли микрофон"
            } catch (_: OutOfMemoryError) {
                "Недостаточно памяти для записи"
            } finally {
                stop(Mode.FAILED)
            }
            main.post {
                if (active !== this || mode == Mode.CANCEL) return@post
                active = null
                if (problem == null) done() else error(problem)
            }
        }
    }
}
