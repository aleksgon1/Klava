package ru.lad.ime

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private val Context.settings by preferencesDataStore("preferences")

@Entity(primaryKeys=["word","ru","scope"])
data class Entry(val word:String,val ru:Boolean,val scope:String,val weight:Int)
@Dao interface Dictionary {
    @Query("SELECT * FROM Entry ORDER BY weight DESC,word") fun all():List<Entry>
    @Insert(onConflict=OnConflictStrategy.REPLACE) fun put(e:Entry)
    @Delete fun delete(e:Entry)
    @Query("DELETE FROM Entry WHERE ru=:ru AND scope!='manual'") fun forget(ru:Boolean)
    @Query("DELETE FROM Entry") fun clear()
}
@Database(entities=[Entry::class],version=1,exportSchema=true)
abstract class Lexicon:RoomDatabase() {abstract fun words():Dictionary}

class LadApp:Application() {
    override fun onCreate() {
        super.onCreate()
        Models.dir=File(noBackupFilesDir,"models").apply{mkdirs()}
        // The speech service must never open another DataStore/Room instance or the lexicon.
        if (getProcessName() == packageName) Store.init(this)
    }
    override fun onTrimMemory(level:Int) {
        super.onTrimMemory(level)
        if(level>=TRIM_MEMORY_RUNNING_LOW) {
            Native.cancel()
            Engines.worker.execute { Engines.unload() }
        }
    }
}

object Store {
    private lateinit var app:Application
    private val queue=CoroutineScope(SupervisorJob()+Executors.newSingleThreadExecutor().asCoroutineDispatcher())
    private val database by lazy { Room.databaseBuilder(app,Lexicon::class.java,"words.db").build() }
    private val dict by lazy { database.words() }
    @Volatile private var prefs=mapOf<String,String>()
    @Volatile var entries=listOf<Entry>()
        private set
    @Volatile private var personalInput=PersonalInput(emptyList())
    @Volatile var predictor:Predict?=null
        private set
    val ready=CompletableDeferred<Unit>()
    val changed=AtomicInteger()
    private val disk=Dispatchers.IO.limitedParallelism(1)
    private val writer=CoroutineScope(disk+SupervisorJob())
    fun init(c:Application) {
        app=c
        queue.launch {
            runCatching {
                prefs=app.settings.data.first().asMap().entries.associate { it.key.name to it.value.toString() }
                reload()
            }
            ready.complete(Unit)
            runCatching {
                predictor = Predict({ app.assets.open(it) }) { name ->
                    app.assets.openFd(name).use { fd ->
                        FileInputStream(fd.fileDescriptor).use { input ->
                            input.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                        }
                    }
                }
            }
        }
    }
    private fun reload(invalidate:Boolean=true) {
        entries=dict.all()
        personalInput=PersonalInput(entries)
        if(invalidate)changed.incrementAndGet()
    }
    fun string(k:String,def:String="")=prefs[k]?:def
    fun bool(k:String,def:Boolean=true)=prefs[k]?.toBooleanStrictOrNull()?:def
    fun num(k:String,def:Int)=prefs[k]?.toIntOrNull()?:def
    fun set(k:String,v:Any?) {
        prefs=if(v==null) prefs-k else prefs+(k to v.toString())
        val snapshot=prefs
        writer.launch { runCatching { app.settings.edit { data ->
            data.clear()
            for((key,value) in snapshot) data[stringPreferencesKey(key)]=value
        } } }
    }
    fun profiles()=prefs.filterKeys{it.startsWith("app.")}
    fun personal(ru:Boolean,profile:String,history:Boolean=true):Map<String,Int> {
        if(profile=="private" || profile=="code")return emptyMap()
        val learned=history && bool("learn",false)
        return entries.filter { it.ru==ru && (it.scope=="manual" || learned &&
            (it.scope==profile || it.weight>=2 && it.scope.startsWith("swap:$profile:"))) }
            .sortedBy { it.weight }.associate { it.word to it.weight }
    }
    fun personalize(text:String,profile:String)=personalInput.replace(text,profile,bool("learn",false))
    fun continuations(ru:Boolean,profile:String,context:String)=
        if(bool("learn",false) && bool("learnPhrases",false))personalInput.context(profile,ru,context) else emptyMap()
    fun names()=entries.filter { it.scope=="manual" || (bool("learn",false) && !it.scope.startsWith("phrase:") &&
        it.weight>=2 && it.word.any(Char::isUpperCase)) }
        .mapTo(mutableSetOf()) { it.word }
    fun correction(old:String,new:String,profile:String) {
        if(!bool("learn",false) || profile in listOf("code","private") || !PersonalInput.replacement(old,new))return
        val key="swap:$profile:"+old.lowercase()
        val reverse="swap:$profile:"+new.lowercase()
        val ru=new.first().lowercaseChar() !in 'a'..'z'
        change(invalidate=false) {
            val previous=entries.firstOrNull { it.scope==key }
            val weight=if(previous?.word.equals(new,true)) previous!!.weight+1 else 1
            if(previous!=null && previous.word!=new)delete(previous)
            entries.firstOrNull { it.scope==reverse && it.word.equals(old,true) }?.let { delete(it) }
            put(Entry(new,ru,key,minOf(50,weight)))
        }
    }
    fun learnPhrase(words:String,ru:Boolean,profile:String) {
        if(!bool("learn",false) || !bool("learnPhrases",false) || profile in listOf("code","private"))return
        val parts=words.split(' ')
        if(parts.size !in 2..3 || !parts.all { Predict.canLearn(it) })return
        val key="phrase:$profile"
        change(invalidate=false) {
            val phrases=entries.filter { it.scope==key && it.ru==ru }
            val count=phrases.firstOrNull { it.word==words }?.weight ?: 0
            if(count==0 && phrases.size>=512)delete(phrases.last())
            put(Entry(words,ru,key,minOf(50,count+1)))
        }
    }
    fun add(e:Entry,old:Entry?=null,then:()->Unit={})=change(then){ put(e); if(old!=null && (old.word!=e.word || old.ru!=e.ru || old.scope!=e.scope)) delete(old) }
    fun learn(word:String,ru:Boolean,profile:String) {
        if(!Predict.canLearn(word) || !bool("learn",false) || profile in listOf("code","private")) return
        // A background weight increase cannot remove a word. Keep the current
        // buttons tappable, and pick up the new weights on the next key.
        change(invalidate=false) {
            if(entries.none { it.word==word && it.scope=="manual" }) {
                val n=entries.firstOrNull { it.word==word && it.ru==ru && it.scope==profile }?.weight?:0
                put(Entry(word,ru,profile,minOf(50,n+1)))
            }
        }
    }
    fun change(then:()->Unit={},invalidate:Boolean=true,op:Dictionary.()->Unit) {
        queue.launch { runCatching { dict.op(); reload(invalidate) }; withContext(Dispatchers.Main){then()} }
    }
    internal fun importWords(selected:List<WordFile.Change>, then:(Boolean)->Unit) {
        queue.launch {
            val ok = runCatching {
                database.runInTransaction {
                    // Never overwrite a spelling changed while the preview was open.
                    check(WordFile.preview(selected.map { it.next.word }, dict.all()) == selected)
                    for (change in selected) {
                        change.previous.forEach(dict::delete)
                        dict.put(change.next)
                    }
                }
                reload()
            }.isSuccess
            withContext(Dispatchers.Main) { then(ok) }
        }
    }
    fun reset(then:()->Unit) {
        prefs=emptyMap()
        writer.launch { app.settings.edit { it.clear() } }
        change(then){ clear() }
    }
}

// The catalogue and SHA-256 pins are part of the signed APK. Both tokenizers for
// GGML/GGUF are embedded. The two NeMo files are pinned to one revision.
data class Weight(val id:String,val title:String,val version:String,val file:String,val size:Long,val sha:String) {
    val path get()=File(Models.dir,file)
    val installed get()=path.isFile && path.length()==size
}
object Models {
    lateinit var dir:File
    val all=listOf(
        Weight("whisper","Whisper small · Q5_1","5359861c","ggml-small-q5_1.bin",190085487L,"ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb"),
        Weight("giga","GigaAM v4 CTC · INT8","d39e2a20","model.int8.onnx",242080937L,"0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462"),
        Weight("tokens","Символы GigaAM-v4","d39e2a20","tokens.txt",843L,"c6a37fab667d53c37e66835c90083808daa116c3993c5e93ce518b5a3896de6e"),
        Weight("qwen","Qwen3 1.7B · Q4_K_M","d7f544ee","Qwen3-1.7B-Q4_K_M.gguf",1107409472L,"b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897")
    )
    fun get(id:String)=all.first{it.id==id}
    fun ready(id:String)=get(id).installed && (id!="giga" || get("tokens").installed)
    private fun digest(d:MessageDigest)=d.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    fun verify(w:Weight):Boolean {
        if(!w.installed) return false
        val d=MessageDigest.getInstance("SHA-256")
        w.path.inputStream().buffered(262144).use { file ->
            val buf=ByteArray(262144)
            while(true){ val n=file.read(buf); if(n<=0) break; d.update(buf,0,n) }
        }
        return digest(d)==w.sha
    }
    @Synchronized fun install(c:Context,uri:Uri):Weight {
        val tmp=File.createTempFile("import",".part",dir)
        try {
            val d=MessageDigest.getInstance("SHA-256")
            val limit=all.maxOf{it.size}
            var count=0L
            requireNotNull(c.contentResolver.openInputStream(uri)).use { src ->
                tmp.outputStream().use { out ->
                    val buf=ByteArray(262144)
                    while(true) {
                        val n=src.read(buf)
                        if(n<=0) break
                        count+=n
                        require(count<=limit)
                        d.update(buf,0,n)
                        out.write(buf,0,n)
                    }
                    out.fd.sync()
                }
            }
            val sha=digest(d)
            val w=all.first { it.size==count && it.sha==sha }
            Engines.unload()
            android.system.Os.rename(tmp.absolutePath,w.path.absolutePath)
            return w
        } finally { tmp.delete() }
    }
}
