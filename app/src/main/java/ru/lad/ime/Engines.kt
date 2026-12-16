package ru.lad.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.*
import java.util.concurrent.Executors

fun interface SpeechEngine { fun recognize(samples:FloatArray,lang:String):String }
fun interface EditorEngine { fun revise(prompt:String):String }

object Engines {
    val worker=Executors.newSingleThreadExecutor()
    private var recognizer:OfflineRecognizer?=null
    // Reuse weights only after explicit dictation. Do not load a model on ordinary typing.
    private var idle:SpeechLink?=null
    private var idleRaw=false
    private var lease=0L
    @Synchronized internal fun openStream(context:Context,raw:Boolean):SpeechLink {
        val ready=idle
        if(ready!=null && idleRaw==raw && ready.alive){
            idle=null
            lease++
            return ready
        }
        unload()
        return SpeechLink(context,"stream",raw)
    }
    @Synchronized internal fun park(model:SpeechLink,raw:Boolean) {
        dropIdle()
        model.reset()
        idle=model
        idleRaw=raw
        val ticket=++lease
        Handler(Looper.getMainLooper()).postDelayed({
            worker.execute { expire(ticket) }
        },30_000)
    }
    @Synchronized private fun expire(ticket:Long){if(lease==ticket)dropIdle()}
    private fun dropIdle(){
        lease++
        val old=idle
        idle=null
        old?.close()
    }
    private fun path(id:String)=Models.get(id).path.absolutePath
    private val whisper=SpeechEngine { samples,lang ->
        closeGiga()
        Native.transcribe(path("whisper"),samples,lang)
    }
    private val giga=SpeechEngine { samples,_ ->
        val r=recognizer ?: run {
            Native.unload()
            val spec=OfflineRecognizerConfig().apply {
                featConfig=FeatureConfig().apply { sampleRate=16000; featureDim=64 }
                modelConfig=OfflineModelConfig().apply {
                    nemo=OfflineNemoEncDecCtcModelConfig().apply { model=path("giga") }
                    tokens=path("tokens")
                    numThreads=3
                    debug=false
                }
            }
            OfflineRecognizer(null,spec).also { recognizer=it }
        }
        val stream=r.createStream()
        try {
            stream.acceptWaveform(samples,16000)
            r.decode(stream)
            r.getResult(stream).text.trim()
        } finally { stream.release() }
    }
    private val qwen=EditorEngine { prompt -> closeGiga(); Native.generate(path("qwen"),prompt,680) }
    @Synchronized fun transcribe(samples:FloatArray,engine:String,lang:String):String {
        if(!Models.ready(engine) || samples.none { kotlin.math.abs(it)>0.008f }) return ""
        dropIdle()
        return runCatching { (if(engine=="giga") giga else whisper).recognize(samples,lang) }.getOrDefault("")
    }
    @Synchronized fun generate(prompt:String):String {
        if(!Models.ready("qwen"))return ""
        dropIdle()
        return runCatching { qwen.revise(prompt) }.getOrDefault("")
    }
    fun corrected(raw:String,names:Set<String>)=Revision.polish(raw,names)
    private fun closeGiga(){recognizer?.release(); recognizer=null}
    @Synchronized fun unload(){dropIdle();closeGiga(); Native.unload()}
}
