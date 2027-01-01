package ru.lad.ime

import android.content.Context
import android.os.Looper
import com.k2fsa.sherpa.onnx.*
import java.util.concurrent.Executors

fun interface SpeechEngine { fun recognize(samples:FloatArray,lang:String):String }
fun interface EditorEngine { fun revise(prompt:String):String }

object Engines {
    val worker=Executors.newSingleThreadExecutor()
    private var recognizer:OfflineRecognizer?=null
    // SpeechService has one decoder. Never issue a second open while LiveSpeech owns it.
    private var idle:SpeechLink?=null
    private var active:SpeechLink?=null
    private var prepared:String?=null

    /** Run on worker when the IME becomes visible. Open weights, without audio or decoding. */
    @Synchronized internal fun prepareSpeech(context:Context,streaming:Boolean,raw:Boolean,fallback:String?):Boolean {
        check(Looper.myLooper()!=Looper.getMainLooper())
        val model=if(streaming) "stream" else fallback?.takeIf { it in listOf("giga","whisper") && Models.ready(it) }
        prepared=model
        active?.let { return it.model==model && it.raw==(streaming && raw) && it.alive }
        if(model==null){dropIdle();return false}
        return runCatching {
            idle=takeSpeech(context,model,streaming && raw)
            true
        }.getOrDefault(false)
    }

    private fun takeSpeech(context:Context,model:String,raw:Boolean):SpeechLink {
        val ready=idle
        if(ready!=null && ready.model==model && ready.raw==raw && ready.alive){
            idle=null
            return ready
        }
        dropIdle()
        closeGiga()
        Native.unload()
        return SpeechLink(context,model,raw)
    }
    @Synchronized internal fun openSpeech(context:Context,model:String,raw:Boolean=false):SpeechLink {
        check(active==null)
        return takeSpeech(context,model,raw).also { active=it }
    }
    @Synchronized internal fun releaseSpeech(link:SpeechLink,reuse:Boolean) {
        if(active!==link)return
        active=null
        // Forget all PCM and hypotheses even on cancellation. Never cache a failed stream.
        if(reuse && prepared==link.model && link.alive && runCatching { link.reset() }.isSuccess){
            idle=link
        } else link.close()
    }
    private fun dropIdle(){
        val old=idle
        idle=null
        old?.close()
    }
    private fun path(id:String)=Models.get(id).path.absolutePath
    private val whisper=SpeechEngine { samples,lang ->
        closeGiga()
        Native.transcribe(path("whisper"),samples,lang)
    }
    @Synchronized internal fun loadGiga():OfflineRecognizer =
        recognizer ?: run {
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
    private val giga=SpeechEngine { samples,_ ->
        val r=loadGiga()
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
        return runCatching { qwen.revise(prompt) }.getOrDefault("")
    }
    fun corrected(raw:String,names:Set<String>)=Revision.polish(raw,names)
    private fun closeGiga(){recognizer?.release(); recognizer=null}
    @Synchronized fun unload(){prepared=null;dropIdle();closeGiga(); Native.unload()}
}
