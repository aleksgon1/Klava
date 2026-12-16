package ru.lad.ime

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel

/**
 * One local GigaAM v4 RNN-T stream. Construct, feed and dispose on the speech worker.
 * Each call accepts only NEW normalized mono 16 kHz PCM and returns the full hypothesis.
 */
class StreamRnnt(context: Context, raw: Boolean = false) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val sessions = ArrayList<OrtSession>(4)
    private val frontend: StatefulGraph
    private val encoder: StatefulGraph
    private val decoder: StatefulGraph
    private val joint: OrtSession
    private val tokens: List<String>
    private val spectrum = StreamRnntMel()
    private val pcm = FloatArray(320)
    private val features = FloatArray(64 * 64)
    private val frameInput = floats(768)
    private val prediction = floats(320)
    private var samplesInWindow = 0
    private var frames = 0
    private var started = false
    private var finished = false
    private var closed = false
    private val text = StringBuilder()
    private var published = ""

    init {
        val assets = context.assets
        val head = if (raw) "raw" else "e2e"
        tokens = assets.open("stream/tokens.$head.txt").bufferedReader().use { reader ->
            reader.readLines().mapIndexed { index, line ->
                require(line.substringAfterLast(' ').toInt() == index)
                line.substringBeforeLast(' ').replace('▁', ' ')
            }
        }
        require(tokens.size == BLANK + 1 && tokens[BLANK] == "<blk>")

        fun open(part: String, threads: Int = 1): OrtSession {
            // AAPT leaves .onnx assets uncompressed. Map just this range of the APK.
            val model = assets.openFd("stream/v4_rnnt_640ms_$part.onnx").use { fd ->
                // Use the underlying APK descriptor. A range-limited stream can apply
                // startOffset itself, causing a double offset on newer Android releases.
                FileInputStream(fd.fileDescriptor).use { input ->
                    input.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                }
            }
            return OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                options.setInterOpNumThreads(1)
                // Avoid the ARM SME/SME2 path implicated in ORT #27282 on SM8850.
                options.addConfigEntry("mlas.disable_kleidiai", "1")
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                options.setCPUArenaAllocator(false)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                env.createSession(model, options).also { sessions.add(it) }
            }
        }
        try {
            frontend = StatefulGraph(open("stream_frontend"), "features", "feature_lengths")
            encoder = StatefulGraph(open("stream_step.int8", 3), "features", "feature_lengths")
            decoder = StatefulGraph(open(head + "_decoder"), "x")
            joint = open(head + "_joint")
        } catch (failure: Throwable) {
            sessions.forEach { it.close() }
            throw failure
        }
    }

    @Synchronized
    fun accept(samples: FloatArray): String {
        check(!closed && !finished)
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(samples.size - offset, pcm.size - samplesInWindow)
            samples.copyInto(pcm, samplesInWindow, offset, offset + count)
            samplesInWindow += count
            offset += count
            if (samplesInWindow == pcm.size) {
                spectrum.write(pcm, features, frames++)
                pcm.copyInto(pcm, 0, 160, 320)
                samplesInWindow = 160
                if (frames == 64) processPacket()
            }
        }
        return published
    }

    @Synchronized
    fun finish(): String {
        check(!closed)
        if (!finished && frames > 0) processPacket()
        finished = true
        return published
    }

    private fun processPacket() {
        // Tail padding is zero in feature space. Lengths prevent emitting padded frames.
        val front = OnnxTensor.createTensor(env, FloatBuffer.wrap(features), longArrayOf(1, 64, 64)).use { mel ->
            integer(frames, 1).use { size ->
                frontend.run("features" to mel, "feature_lengths" to size)
            }
        }
        val encoded = encoder.run(
            "features" to front.tensor("pre_encoded"),
            "feature_lengths" to front.tensor("encoded_lengths")
        )
        val count = encoded.tensor("encoded_lengths").longBuffer.get(0).toInt()
        if (count > 0) decode(encoded.tensor("encoded"), count)
        published = text.toString().trim()
        features.fill(0f)
        frames = 0
    }

    private fun predict(token: Int) {
        integer(token, 1, 1).use { label ->
            val output = decoder.run("x" to label).tensor("dec")
            // Predictor emits [1,1,320], joint consumes [1,320,1].
            prediction.clear()
            prediction.put(output.floatBuffer)
            prediction.rewind()
        }
        started = true
    }

    private fun decode(encoded: OnnxTensor, count: Int) {
        if (!started) predict(BLANK)
        val data = encoded.floatBuffer
        val stride = encoded.info.shape[2].toInt()
        check(count in 1..stride)
        // Both tensors view direct buffers. Keep their storage, changing only the data.
        OnnxTensor.createTensor(env, frameInput, longArrayOf(1, 768, 1)).use { enc ->
            OnnxTensor.createTensor(env, prediction, longArrayOf(1, 320, 1)).use { dec ->
                val inputs = mapOf("enc" to enc, "dec" to dec)
                for (frame in 0 until count) {
                    for (i in 0 until 768) frameInput.put(i, data[i * stride + frame])
                    for (symbol in 0 until 10) {
                        val token = joint.run(inputs).use { result ->
                            val logits = result.tensor("joint").floatBuffer
                            var best = BLANK
                            for (i in 0 until BLANK) if (logits[i] > logits[best]) best = i
                            best
                        }
                        if (token == BLANK) break
                        if (token != 0) text.append(tokens[token])
                        predict(token)
                    }
                }
            }
        }
    }

    /** Keep only the latest native states. Each graph consumes them before they are freed. */
    private inner class StatefulGraph(private val session: OrtSession, vararg direct: String) {
        private val states = session.inputInfo.filterKeys { it !in direct }.mapValues {
            it.value.info as TensorInfo
        }
        private var previous: OrtSession.Result? = null

        fun run(vararg data: Pair<String, OnnxTensor>): OrtSession.Result {
            val inputs = hashMapOf(*data)
            val old = previous
            val initial = ArrayList<OnnxTensor>()
            try {
                for ((name, info) in states) {
                    val output = when (name) {
                        "hi" -> "ho"
                        "ci" -> "co"
                        else -> "next_$name"
                    }
                    inputs[name] = old?.tensor(output) ?: zero(info).also { initial.add(it) }
                }
                val next = session.run(inputs)
                previous = next
                old?.close()
                return next
            } finally {
                initial.forEach { it.close() }
            }
        }

        fun reset() {
            previous?.close()
            previous = null
        }
    }

    // All initial caches are read-only zeroes. Share one buffer sized for the largest.
    private val zeros = floats(32 * 768)
    private fun zero(info: TensorInfo): OnnxTensor {
        if (info.type == OnnxJavaType.INT64) return integer(0, 1)
        val shape = info.shape.apply { for (i in indices) if (this[i] < 0) this[i] = 1 }
        val size = shape.fold(1) { n, v -> n * v.toInt() }
        return OnnxTensor.createTensor(env, zeros.duplicate().apply { limit(size) }, shape)
    }

    private fun integer(n: Int, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(n.toLong())), shape)

    private fun OrtSession.Result.tensor(name: String) = get(name).get() as OnnxTensor

    @Synchronized
    fun reset() {
        check(!closed)
        decoder.reset()
        encoder.reset()
        frontend.reset()
        samplesInWindow = 0
        frames = 0
        started = false
        finished = false
        pcm.fill(0f)
        features.fill(0f)
        spectrum.clear()
        for (i in 0 until frameInput.capacity()) frameInput.put(i, 0f)
        for (i in 0 until prediction.capacity()) prediction.put(i, 0f)
        text.clear()
        published = ""
    }

    @Synchronized
    override fun close() {
        if (closed) return
        reset()
        closed = true
        sessions.forEach { it.close() }
        sessions.clear()
    }

    private companion object {
        const val BLANK = 1024
        fun floats(size: Int): FloatBuffer =
            ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
