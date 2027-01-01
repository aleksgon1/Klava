package ru.lad.ime

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.*
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.concurrent.Executors
import kotlinx.coroutines.*

class LadIme:InputMethodService() {
    private val main=Handler(Looper.getMainLooper())
    private val ranking=Executors.newSingleThreadExecutor()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val revise=Reviser()
    @Volatile private var modelEpoch=0L
    private var preparing=false
    private lateinit var base:LinearLayout
    private lateinit var extra:LinearLayout
    private lateinit var top:LinearLayout
    private lateinit var keys:KeysView
    private var candidates=listOf<TextView>()
    private var io:FieldIO?=null
    private var session=0L
    @Volatile private var generation=0L
    private var field=Field()
    private var active=false
    private var pkg=""
    private var profile="normal"
    private var ru=true
    private var manualPrivate=false
    private val privateMode get()=field.locked || manualPrivate || profile=="private" || !Store.ready.isCompleted
    private val prose get()=!privateMode && field.kind=="text" && profile!="code"
    private val canSwipe get()=!privateMode && field.swipeable && profile!="code" &&
        Store.bool("swipe") && emojiQuery==null
    private val suggest get()=prose && field.suggestions && Store.bool("suggest")
    private val canLearn get()=prose && field.learn && Store.bool("allow.$pkg")
    private var wide=false
    private var caps=false
    private var shift:Boolean?=null
    private var automatic=false
    private var shiftTime=-1000L
    private var spaceTime=-1000L
    private var pending:InputAnchor?=null
    private var wordStart:Span?=null
    private var selectedWords:Span?=null
    private var anchor:Int?=null
    private var prefix=""
    private var typed=""
    private var catalogVersion=-1
    private var swiping=false
    private data class Separator(val generation:Long,val editor:FieldIO,val at:InputAnchor,val key:String)
    private var held:Separator?=null
    private var correcting=-1L
    private val busy get()=swiping || held!=null
    // A second stroke may finish while a slower device is ranking the first.
    private val waiting=ArrayDeque<()->Unit>()
    private var replacements:View?=null
    private var proposed:String?=null
    private var proposalFor=""
    private var emojiQuery:String?=null
    private val dark get()=resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
    private var preview:Span?=null
    private val suppressed=mutableSetOf<String>()
    private data class Remember(val at:Span,val old:String,val now:String,val auto:Boolean=false)
    private var undo:Remember?=null
    private val screen=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){endSession()}
    }
    override fun onCreate() {
        super.onCreate()
        val filter=IntentFilter(Intent.ACTION_SCREEN_OFF)
        if(Build.VERSION.SDK_INT>=33) registerReceiver(screen,filter,Context.RECEIVER_NOT_EXPORTED) else registerReceiver(screen,filter)
    }
    override fun onDestroy() {
        endSession()
        unregisterReceiver(screen)
        ranking.shutdownNow()
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
    override fun onEvaluateFullscreenMode()=false
    override fun onCreateInputView():View {
        base=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(0xffe6eeef.toInt())
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            reserveSystemButtons(this)
        }
        extra=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        top=LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL}
        keys=KeysView(this,::event,::swipe)
        keys.prefer={a,b->suggest && Store.predictor?.prefer(prefix,a,b,ru)==true}
        keys.addOnLayoutChangeListener { _,l,_,r,_,_,_,_,_ ->
            val w=r-l>=px(600)
            if(wide!=w){wide=w; keys.post { if(active) configure() } }
        }
        base.addView(extra)
        base.addView(top,-1,px(45))
        base.addView(keys,-1,-2)
        return base
    }
    // Some foldable IME windows consume navigation insets in the parent, some overlay
    // the hide/switch controls. Measure from the actual bottom of the input panel.
    private fun reserveSystemButtons(panel:View) {
        var bars=android.graphics.Insets.NONE
        val position=IntArray(2)
        val mask=WindowInsets.Type.displayCutout() or WindowInsets.Type.navigationBars()
        fun update(){
            val minimum=px(Store.num("navRoom",NavigationRoom.DEFAULT_DP).coerceIn(0,NavigationRoom.MAX_DP))
            val root=panel.rootView
            root.getLocationOnScreen(position)
            val rootBottom=position[1]+root.height
            panel.getLocationOnScreen(position)
            val bottom=position[1]+panel.height
            val frame=if(panel.isLaidOut)maxOf(rootBottom,
                window?.window?.windowManager?.currentWindowMetrics?.bounds?.bottom ?: rootBottom) else bottom
            val needed=NavigationRoom.padding(bars.bottom,minimum,frame,bottom)
            if(panel.paddingBottom!=needed || panel.paddingLeft!=bars.left || panel.paddingRight!=bars.right)
                panel.setPadding(bars.left,0,bars.right,needed)
        }
        panel.setOnApplyWindowInsetsListener { v,insets->
            val visible=insets.getInsets(mask)
            val stable=(v.rootWindowInsets ?: insets).getInsetsIgnoringVisibility(mask)
            val gestures=insets.getInsets(WindowInsets.Type.mandatorySystemGestures())
            bars=android.graphics.Insets.of(maxOf(visible.left,stable.left),0,
                maxOf(visible.right,stable.right),maxOf(visible.bottom,stable.bottom,gestures.bottom))
            update()
            insets
        }
        panel.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> update() }
    }
    override fun onStartInput(info:EditorInfo,restarting:Boolean) {
        super.onStartInput(info,restarting)
        endSession()
        field=Field.read(info)
        pkg=info.packageName.orEmpty()
    }
    override fun onStartInputView(info:EditorInfo,restarting:Boolean) {
        super.onStartInputView(info,restarting)
        endSession()
        session++
        field=Field.read(info)
        pkg=info.packageName.orEmpty()
        val ic=currentInputConnection ?:return
        io=FieldIO(ic,session,info.initialSelStart,info.initialSelEnd)
        active=true
        val navAppearance=WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window?.window?.insetsController?.setSystemBarsAppearance(if(dark)0 else navAppearance,navAppearance)
        base.setBackgroundColor(if(dark)0xff142123.toInt() else 0xffe6eeef.toInt())
        extra.setBackgroundColor(0xffe6eeef.toInt())
        keys.resetPage()
        configure()
        scope.launch {
            val id=session
            Store.ready.await()
            if(id!=session || !active)return@launch
            ru=Store.bool("ru")
            base.requestApplyInsets()
            profile=Store.string("app.$pkg","normal")
            manualPrivate=Store.bool("privacy",false)
            refresh()
            repeat(50){
                if(id!=session || !active || privateMode)return@launch
                if(Store.predictor!=null) {updateCandidates();return@launch}
                delay(100)
            }
        }
    }
    override fun onFinishInputView(finishingInput:Boolean){endSession();super.onFinishInputView(finishingInput)}
    override fun onFinishInput(){endSession();super.onFinishInput()}
    override fun onWindowHidden(){endSession();super.onWindowHidden()}
    override fun onTrimMemory(level:Int){
        if(level>=10 && (level!=TRIM_MEMORY_UI_HIDDEN || !isInputViewShown)){
            cancelVoice();revise.cancel();Native.cancel()
            if(::extra.isInitialized) hidePanel()
            releaseModels()
        }
        super.onTrimMemory(level)
    }
    private fun endSession() {
        if(!active && io==null)return
        active=false
        session++
        clearLocal()
        io=null
        if(::top.isInitialized)top.removeAllViews()
        candidates=emptyList()
        releaseModels()
    }
    private fun releaseModels(){
        modelEpoch++
        preparing=false
        revise.editor?.close()
        revise.editor=null
        Engines.worker.execute {Engines.unload()}
    }
    private fun speechModel(streaming:Boolean):String {
        val choice=Store.string("voice")
        return when {
            choice in listOf("giga","whisper") && (!streaming || Models.ready(choice)) -> choice
            Models.ready("giga") -> "giga"
            else -> "whisper"
        }
    }
    private fun prepareSpeech(){
        if(!prose || !active || preparing || !keys.isShown || !isInputViewShown)return
        val streaming=Store.bool("streaming")
        val fallback=speechModel(streaming).takeIf { Models.ready(it) }
        if(!streaming && fallback==null)return
        val raw=Store.string("punctuation","auto")!="auto"
        val ticket=modelEpoch
        val app=applicationContext
        preparing=true
        Engines.worker.execute {
            if(modelEpoch==ticket)runCatching { Engines.prepareSpeech(app,streaming,raw,fallback) }
        }
    }
    private fun prepareEditor(explicit:Boolean=false):WarmEditor? {
        if(!prose || !active || (!explicit && !Store.bool("neuralCleanup")))return null
        revise.editor?.let { return it }
        if(!Models.ready("qwen"))return null
        return WarmEditor(applicationContext).also { revise.editor=it }
    }
    override fun onWindowShown(){
        super.onWindowShown()
        if(::keys.isInitialized)keys.post { prepareSpeech() }
    }
    private fun clearLocal(){
        generation++
        cancelVoice()
        revise.cancel()
        if(::keys.isInitialized){keys.cancelGesture();hidePanel()}
        waiting.clear();swiping=false;held=null;correcting=-1
        prefix="";typed="";suppressed.clear();undo=null
        pending=null;wordStart=null;selectedWords=null;anchor=null;preview=null
        caps=false;shift=null;automatic=false;shiftTime=-1000;spaceTime=-1000;proposed=null;proposalFor=""
        candidates.forEach {it.text="";it.contentDescription=null;it.setOnClickListener(null)}
    }
    private fun valid(e:FieldIO)=active && io===e && e.session==session && currentInputConnection===e.ic && currentInputEditorInfo?.packageName==pkg && isInputViewShown
    private fun configure(){
        if(!::keys.isInitialized)return
        val land=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
        val row=Store.num(if(land)"rowL" else "rowP",if(land)38 else 50)
        val config=KeysConfig(ru,shift?:automatic,caps,privateMode,
            if(field.kind=="text" && profile=="code") "code" else field.kind,
            if(wide)Store.string("wide","split") else Store.string("narrow","normal"),
            Store.bool("digits"),Store.bool("hints"),Store.bool("haptic"),Store.bool("trail"),Store.num("trailColor",0xff00887d.toInt()),
            suggest && Store.bool("dynamic"),canSwipe,
            Store.string("globe","left"),Store.bool("compact",false),row,Store.num("gap",72),Store.num("hold",350),Store.num("langDp",32),field.enter,field.signed,field.decimal)
        keys.configure(config)
    }
    private fun refresh(){
        if(!active)return
        toolbar()
        recase()
        configure()
        updateCandidates()
        if(prose){
            // Let the first frame reach the screen before starting background work.
            val ticket=modelEpoch
            keys.postOnAnimation { keys.post { if(ticket==modelEpoch)prepareSpeech() } }
        } else if(preparing || revise.editor!=null)releaseModels()
    }
    private fun recase(){
        automatic=false
        if(!prose || !Store.bool("cap") || emojiQuery!=null)return
        val mask=field.flags and (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if(mask!=0) automatic=(io?.ic?.getCursorCapsMode(mask)?:0)!=0
    }
    private fun toolbar(){
        top.setBackgroundColor(if(dark)0xff142123.toInt() else 0xffe6eeef.toInt())
        top.removeAllViews()
        candidates=emptyList()
        fun add(v:View,w:Float){top.addView(v,LinearLayout.LayoutParams(0,-1,w).apply{setMargins(px(1),px(3),px(1),px(3))})}
        if(privateMode) {
            add(label(if(field.locked)"Защищённое поле" else "Только касания",14,if(dark)Color.WHITE else 0xff143735.toInt()),2f)
            add(action(if(field.locked)"Приватно 🔒" else "Приватно ✓",true){
                if(!field.locked) togglePrivate()
            },1.25f)
            return
        }
        if(suggest) {
            candidates=List(3){label("",14).apply{
                gravity=Gravity.CENTER;isSingleLine=true;ellipsize=android.text.TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(12,15,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                setPadding(px(2),0,px(2),0)
            }}
            candidates.forEach {add(it,1.12f)}
        } else add(action("Клавдия · "+if(ru)"RU" else "EN"){menu()}.apply {
            setPadding(px(3),0,px(3),0)
            setHorizontallyScrolling(false)
            setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_DIP)
        },1.6f)
        if(prose)add(iconButton("mic","Диктовка",dark){voice()},.66f)
        add(iconButton("edit","Редактор",dark){editor()},.65f)
        add(iconButton("emoji","Эмодзи",dark){emojis()},.65f)
        add(iconButton("lock","Приватно",dark){togglePrivate()},.65f)
        add(iconButton("more","Меню",dark){menu()},.62f)
    }
    private fun togglePrivate(){
        if(field.locked)return
        clearLocal()
        if(profile=="private"){profile="normal";Store.set("app.$pkg",null)}
        else {manualPrivate=!manualPrivate;Store.set("privacy",manualPrivate)}
        refresh()
    }
    private fun updateCandidates() {
        if(busy || recording!=null)return
        val ticket=++generation
        val e=io?:return
        proposed=null;proposalFor="";correcting=-1
        candidates.forEach{it.text="";it.contentDescription=null;it.setOnClickListener(null)}
        if(!suggest || emojiQuery!=null || !active)return
        val p=Store.predictor?:return
        val b=e.before()
        val w=if(pending!=null) "" else Words.token(b)
        // A search field may have been cleared by its own button while the
        // input connection remained active. Keep only a suffix we typed.
        if(w.isNotEmpty() && typed.length>w.length && typed.endsWith(w))typed=w
        prefix=w
        val ctx=b.dropLast(w.length)
        val lang=ru
        val mode=profile
        val version=Store.changed.get()
        val safe=!Words.guarded(b) && w.lowercase() !in suppressed && typed==w
        val auto=Store.bool("correct") && safe && w.length in 4..24
        if(auto)correcting=ticket
        ranking.execute {
            if(ticket!=generation)return@execute
            val personal=Store.personal(lang,mode)
            if(ticket!=generation)return@execute
            val fix=if(auto)runCatching { p.correct(w,ctx,lang,personal,mode) }.getOrNull() else null
            if(auto)main.post {
                if(ticket!=generation || !active || privateMode)return@post
                correcting=-1
                if(version==Store.changed.get()){
                    proposed=fix;proposalFor=b;catalogVersion=version
                }
                held?.takeIf { it.generation==ticket }?.let(::releaseSeparator)
            }
            if(ticket!=generation)return@execute
            val list=p.suggest(w,ctx,lang,personal,mode)
            val hint=if(Store.bool("emoji") && (w.isNotEmpty() || b.lastOrNull()?.let{ it in ".!?" }==true))p.emojiHint(b) else null
            val ordered=if(fix!=null) (listOf(w,fix)+list).distinct().take(3) else list
            val result=if(hint==null)ordered else ordered.take(2)+hint
            main.post {
                if(ticket!=generation || !active || privateMode)return@post
                if(version!=Store.changed.get()){updateCandidates();return@post}
                candidates.forEachIndexed { i,v ->
                    val value=result.getOrNull(i)?:return@forEachIndexed
                    v.text=value
                    v.contentDescription=if(w.isEmpty() && value!=hint)"Следующее слово $value" else value
                    v.setTextColor(if(dark) {if(value==fix)0xff8defde.toInt() else Color.WHITE}
                        else if(value==fix)0xff006d66.toInt() else 0xff143735.toInt())
                    v.setOnClickListener {
                        if(ticket!=generation || !valid(e) || e.before()!=b || version!=Store.changed.get())return@setOnClickListener
                        if(value==hint){ putEmoji(value);return@setOnClickListener }
                        val mark=e.anchor()?:return@setOnClickListener
                        if(mark.selected.isNotEmpty())return@setOnClickListener
                        val sep=if(w.isEmpty() && pending?.matches(mark)==true && Store.bool("spaces"))" " else ""
                        val chosen=sep+when {caps->value.uppercase();shift?:automatic->value.replaceFirstChar(Char::uppercaseChar);else->value}
                        val snap=mark.span()
                        val ok=if(snap!=null)e.replace(snap,w,chosen)
                            else w.isEmpty() && pending?.matches(mark)==true && e.ic.commitText(chosen,1)
                        if(ok){
                            prepareEditor()
                            if(replacements!=null)hidePanel()
                            remember(w,chosen)
                            pending=e.anchor()
                            typed="";shift=null
                            afterKey()
                        }
                    }
                }
            }
        }
    }
    private fun offerReplacements(e:FieldIO,at:Span,values:List<String>){
        if(!suggest || values.size<2 || !at.left.endsWith(values.first()))return
        val original=values.first()
        val buttons=values.drop(1).take(2).map { replacement ->
            action(replacement) {
                if(busy || !valid(e) || !suggest || pending?.span()!=at || !e.replace(at,original,replacement))return@action
                hidePanel()
                remember(original,replacement)
                pending=e.anchor()
                if(canLearn && !Words.guarded(at.left)) Store.learn(replacement,ru,profile)
                afterKey()
            }.apply { contentDescription="Заменить $original на $replacement" }
        }
        val row=line(label("Заменить",13).apply {gravity=Gravity.CENTER;isSingleLine=true},*buttons.toTypedArray())
        show(row)
        replacements=row
    }
    private fun swipe(points:List<TracePoint>,map:Map<Char,Pair<Float,Float>>) {
        val e=io?:return
        if(!canSwipe || !valid(e))return
        if(busy){
            if(waiting.size<50)waiting.addLast{swipe(points,map)}
            return
        }
        val snap=e.anchor()?:return say("Редактор не показал позицию курсора")
        if(replacements==null)stopWork()
        val ticket=++generation
        swiping=true
        val p=Store.predictor
        if(p==null){
            // A first gesture can finish before the background dictionary load.
            scope.launch {
                var attempts=0
                while(ticket==generation && Store.predictor==null && attempts++<30)delay(40)
                if(ticket!=generation)return@launch
                swiping=false
                if(!valid(e) || !canSwipe || !snap.matches(e.anchor())){waiting.clear();return@launch}
                if(Store.predictor==null)say("Словари загружаются") else swipe(points,map)
                drainKeys()
            }
            return
        }
        val lang=ru
        val mode=profile
        val useHistory=suggest && field.learn
        val context=if(suggest) snap.left.takeLast(320) else ""
        ranking.execute {
            val options=runCatching{
                p.swipe(points,map,context,lang,if(useHistory) Store.personal(lang,mode) else emptyMap(),mode)
            }.getOrDefault(emptyList())
            main.post {
                if(ticket!=generation)return@post
                swiping=false
                if(!valid(e) || !canSwipe){waiting.clear();return@post}
                if(replacements!=null)hidePanel()
                if(options.isNotEmpty()) {
                    val list=options.map{when{caps->it.uppercase();shift?:automatic->it.replaceFirstChar(Char::uppercaseChar);else->it}}
                    val priorWord=snap.left.lastOrNull()?.isLetter()==true ||
                        (snap.left.isEmpty() && pending?.matches(snap)==true)
                    val sep=if(field.spaceBetweenWords && snap.selected.isEmpty() && Store.bool("spaces") &&
                        priorWord && !Words.guarded(snap.left))" " else ""
                    val v=sep+list.first()
                    val accepted=e.commitGesture(snap,v)
                    if(accepted==null){waiting.clear();return@post}
                    if(accepted) {
                        prepareEditor()
                        if(suggest)remember(snap.selected,v) else undo=null
                        typed="";shift=null;recase();configure()
                        pending=if(field.spaceBetweenWords) e.anchor()?.takeIf {
                            it.selected.isEmpty() && (it.left.endsWith(v) || (it.start==null && it.left.isEmpty()))
                        } else null
                        pending?.span()?.let { offerReplacements(e,it,list) }
                        updateCandidates()
                    } else say("Редактор не принял слово")
                } else {
                    say("Слово не найдено. Можно набрать по буквам.")
                    updateCandidates()
                }
                drainKeys()
            }
        }
    }
    private fun drainKeys(){
        while(!busy && waiting.isNotEmpty()) waiting.removeFirst().invoke()
    }
    private fun afterKey(){recase();configure();updateCandidates()}
    private fun remember(old:String,now:String,auto:Boolean=false){
        val at=io?.snapshot()
        undo=if(at!=null && !privateMode && at.left.endsWith(now))Remember(at,old,now,auto) else null
    }
    private fun restore():Boolean {
        val e=io?:return false
        val r=undo?:return false
        undo=null
        if(privateMode || !valid(e) || !e.replace(r.at,r.now,r.old))return false
        pending=null
        if(r.auto){
            val word=r.old.trimEnd(' ',',','.','!','?',':',';')
            suppressed+=word.lowercase()
            if(word.isNotEmpty() && canLearn)Store.learn(word,ru,profile)
        }
        typed="";spaceTime=-1000
        afterKey()
        return true
    }
    private fun event(cmd:String) {
        val e=io?:return
        if(!active)return
        if(cmd==":geometry") {
            // An already completed gesture carries its own immutable key map.
            // KeysView cancels any unfinished touch when it changes size.
            cancelVoice();revise.cancel();preview=null;hidePanel();return
        }
        if(busy){if(waiting.size<50)waiting.addLast{event(cmd)};return}
        if(emojiQuery!=null && cmd !in listOf(":lang",":shift",":menu")){
            val old=emojiQuery.orEmpty()
            val query=when(cmd) {
                ":del" -> old.dropLast(1)
                ":space" -> old+" "
                ":enter" -> {hidePanel();return}
                else -> if(cmd.length>1 && cmd.startsWith(":"))old else old+cmd
            }
            emojis(query.take(48))
            return
        }
        if(!valid(e))return
        if(cmd.startsWith(":selectWords:") || cmd==":cancelWords" || cmd==":deleteWords"){
            if(!privateMode) wordGesture(cmd,e)
            return
        }
        if(correcting==generation && suggest && (cmd==":space" || cmd in listOf(".",",","!","?",":",";"))){
            val snap=e.anchor()
            if(snap?.start!=null && snap.selected.isEmpty() && snap.left.endsWith(typed)){
                val key=Separator(generation,e,snap,cmd)
                held=key
                // A cold first lookup may take longer on slower devices.
                // Release immediately on completion, or type literally on timeout.
                main.postDelayed({releaseSeparator(key)},220)
                return
            }
        }
        stopWork()
        val now=SystemClock.uptimeMillis()
        when {
            cmd==":shift" -> {
                if(now-shiftTime<=400){caps=true;shift=null;shiftTime=-1000}
                else {shift=if(caps)false else !(shift?:automatic);caps=false;shiftTime=now}
                configure();return
            }
            cmd==":lang" -> {
                ru=!ru
                Store.set("ru",ru)
                if(!privateMode)e.ic.finishComposingText()
                typed="";shift=null;caps=false;pending=null;undo=null
                refresh();return
            }
            cmd==":enter" -> {
                if(field.multi)e.ic.commitText("\n",1)
                else if(field.action!=EditorInfo.IME_ACTION_NONE && field.action!=EditorInfo.IME_ACTION_UNSPECIFIED)e.ic.performEditorAction(field.action)
                else e.key(KeyEvent.KEYCODE_ENTER)
                pending=null;typed="";undo=null
            }
            cmd==":del" -> {
                if(privateMode){e.key(KeyEvent.KEYCODE_DEL);return}
                if(undo?.auto==true && restore())return
                e.delete();typed=typed.dropLast(1);pending=null;undo=null
            }
            privateMode -> {
                if(cmd==":space")e.ic.commitText(" ",1) else if(!cmd.startsWith(":") || cmd.length==1)e.ic.commitText(cmd,1)
                shift=null;configure();return
            }
            cmd==":mic" -> {voice();return}
            cmd==":menu" -> {menu();return}
            cmd.startsWith(":cursor:") -> {move(cmd.substringAfterLast(':').toInt());return}
            cmd.startsWith(":line:") -> {
                val steps=cmd.substringAfterLast(':').toInt()
                repeat(kotlin.math.abs(steps).coerceAtMost(10)){e.key(if(steps<0)KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN)}
                typed="";pending=null
            }
            else -> {
                val s=if(cmd==":space") " " else cmd
                if(s.length>1 && s.startsWith(':'))return
                insert(e,s,now)
            }
        }
        if(cmd!=":space")spaceTime=-1000
        shiftTime=-1000
        afterKey()
    }
    // A fast space can beat the background ranker. Wait without blocking the UI,
    // then replay later keys (including undo) against the same editor in order.
    private fun releaseSeparator(key:Separator) {
        if(held!==key)return
        held=null
        correcting=-1
        if(generation!=key.generation || !valid(key.editor) || !key.at.matches(key.editor.anchor())){
            waiting.clear()
            return
        }
        event(key.key)
        drainKeys()
    }
    private fun insert(e:FieldIO,s:String,now:Long){
        val space=s==" "
        val boundary=space || s in listOf(".",",","!","?",":",";")
        val letter=s.firstOrNull()?.isLetter()==true
        val left=if(prose && boundary)e.before() else ""
        val w=Words.token(left)
        val supported=prose && !Words.guarded(left)
        val fix=if(supported && suggest && left==proposalFor && w==typed && catalogVersion==Store.changed.get())proposed else null
        val mark=if(pending!=null && field.spaceBetweenWords)e.anchor() else null
        val snap=if((space || fix!=null) && prose)mark?.span()?:e.snapshot() else null
        val deferred=letter && pending?.matches(mark)==true && Store.bool("spaces") &&
            (mark?.left?.isEmpty()==true || mark?.left?.lastOrNull()?.let { it.isLetter() || it in ")]»”" }==true)
        pending=null
        undo=null
        var done=false
        if(snap!=null && snap.selected.isEmpty()){
            if(space && field.suggestions && Store.bool("double") && Words.doubleSpace(left,now-spaceTime) && e.replace(snap," ",". ")) {
                remember(" ",". ",true);done=true
            } else if(boundary && fix!=null && w.isNotEmpty() && e.replace(snap,w,fix+s)) {
                remember(w+s,fix+s,true)
                val saved=undo
                show(line(label("$w → $fix",14),action("Отменить",true){
                    if(saved!=null && undo===saved && restore()) hidePanel() else say("Текст изменился")
                }))
                done=true
            }
        }
        if(!done) {
            val value=if(deferred)" "+s else s
            if(!e.ic.commitText(value,1))return
            if(space && supported && typed==w && w.isNotEmpty() && canLearn && snap?.selected?.isEmpty()==true)
                Store.learn(w,ru,profile)
        }
        if(s.isNotEmpty())prepareEditor()
        typed=if(letter && prose)(if(deferred)s else typed+s).takeLast(48) else ""
        if(space)spaceTime=if(done)-1000 else now
        if(letter)shift=null
        anchor=null
    }
    private fun move(amount:Int){
        val e=io?:return
        if(privateMode)return
        if(e.move(amount,anchor)==null)repeat(kotlin.math.abs(amount).coerceAtMost(20)){
            e.key(if(amount<0)KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        typed="";pending=null;undo=null;afterKey()
    }
    private fun wordGesture(cmd:String,e:FieldIO) {
        if(cmd.startsWith(":selectWords:")) {
            if(wordStart==null){stopWork();wordStart=e.snapshot()?.takeIf{it.selected.isEmpty()}}
            val start=wordStart?:return
            if(e.snapshot()!=(selectedWords?:start)){wordStart=null;selectedWords=null;return}
            val n=Words.wordsBack(start.left,cmd.substringAfterLast(':').toInt())
            if(e.ic.setSelection(start.start-n,start.start)) selectedWords=e.snapshot()
        } else {
            val start=wordStart
            val current=selectedWords
            wordStart=null;selectedWords=null
            if(start==null || current==null || e.snapshot()!=current)return
            if(cmd==":deleteWords" && current.selected.isNotEmpty() && start.left.endsWith(current.selected)){
                if(e.ic.commitText("",1))remember(current.selected,"")
            } else e.ic.setSelection(start.start,start.end)
            pending=null;typed="";afterKey()
        }
    }
    private fun stopWork(){
        if(recording!=null)cancelVoice()
        revise.cancel()
        if(::extra.isInitialized && extra.childCount>0)hidePanel()
    }
    private fun hidePanel(){
        if(!::extra.isInitialized)return
        replacements=null
        extra.removeAllViews()
        preview=null
        if(emojiQuery!=null){emojiQuery=null;configure()}
    }
    private fun show(vararg views:View){
        replacements=null
        extra.removeAllViews()
        views.forEach { extra.addView(it) }
    }
    private fun say(s:String){
        val v=label(s,14)
        show(v)
        main.postDelayed({if(v.parent===extra)hidePanel()},3200)
    }
    private fun menu(){
        if(privateMode)return
        stopWork()
        fun layout(name:String,mode:String)=action(name){Store.set(if(wide)"wide" else "narrow",mode);hidePanel();configure()}
        show(track(action("Настройки",true){launch("Home")},action("Профиль"){profiles()},action("Редактор"){editor()},
                action("Язык · "+if(ru)"RU" else "EN"){event(":lang")},action("Сменить клавиатуру"){getSystemService(InputMethodManager::class.java).showInputMethodPicker()}),
            track(layout("Обычная","normal"),layout("К левой","left"),layout("К правой","right"),layout("Разделить","split"),action("Закрыть"){hidePanel()}))
    }
    private fun launch(name:String){
        stopWork()
        startActivity(Intent().setClassName(this,"ru.lad.ime.$name").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun profiles(){
        fun item(name:String,value:String)=action(name,profile==value) {
            clearLocal()
            profile=value
            Store.set("app.$pkg",value)
            refresh()
        }
        show(label(pkg,13),track(item("Обычный","normal"),item("Чат","chat"),item("Работа","work"),item("Код","code"),item("Приватно","private")),
            line(action(if(Store.bool("allow.$pkg"))"Не обучать здесь" else "Разрешить обучение"){
                Store.set("app.$pkg",profile)
                Store.set("allow.$pkg",!Store.bool("allow.$pkg"));profiles()
            },action("Снять профиль"){Store.set("app.$pkg",null);Store.set("allow.$pkg",null);profile="normal";hidePanel();refresh()}))
    }
    private fun editor(){
        if(privateMode)return
        stopWork()
        val e=io?:return
        fun context(name:String,id:Int)=action(name) {
            if(valid(e))e.ic.performContextMenuAction(id)
            pending=null;typed="";afterKey()
        }
        val edits=track(action("Исправить",true){compare("fix")},action("Регистр"){compare("case")},action("Emojify"){compare("emoji")},
            action("ПРОПИСНЫЕ"){compare("upper")},action("строчные"){compare("lower")},action("Закрыть"){hidePanel()})
        val arrows=track(action("←"){move(-1)},action("→"){move(1)},action("↑"){e.key(KeyEvent.KEYCODE_DPAD_UP)},action("↓"){e.key(KeyEvent.KEYCODE_DPAD_DOWN)},
            action("Выделять",anchor!=null){anchor=if(anchor==null)e.snapshot()?.start else null;editor()},
            action("Начало"){e.ic.setSelection(anchor?:0,0)},action("Конец"){
                val x=e.ic.getExtractedText(ExtractedTextRequest(),0)
                if(x?.text!=null && x.partialStartOffset<0){val end=x.startOffset+x.text.length;e.ic.setSelection(anchor?:end,end)}
                else e.key(KeyEvent.KEYCODE_MOVE_END)
            })
        val tools=track(context("Всё",android.R.id.selectAll),context("Копировать",android.R.id.copy),context("Вставить",android.R.id.paste),
            action("Отменить"){if(restore())hidePanel() else say("Нет доступной правки")},action("Готово"){anchor=null;hidePanel()})
        if(prose)show(edits,arrows,tools) else show(arrows,tools)
    }
    private fun compare(kind:String){
        val e=io?:return
        if(!prose || !valid(e))return
        stopWork()
        val t=e.snapshot()
        val a=t?.segment() ?: e.ic.getSelectedText(0)?.toString() ?: e.before(1001)
        if(a.length>1000)return say("Выделите часть текста до 1 000 символов")
        preview=t
        if(kind=="fix" || kind=="emoji")prepareEditor(explicit=true)
        show(line(label("Обработка…"),action("Отменить"){stopWork()}))
        revise.request(a,kind) { b,note ->
            if(!valid(e) || !prose || t!=e.snapshot()) {hidePanel();return@request}
            if(b==null || b==a) {say(note);return@request}
            val content=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                if(note.isNotBlank())addView(label(note,12))
                addView(label(difference(a,b,false)))
                addView(label(difference(a,b,true)))
            }
            val scroll=ScrollView(this).apply { addView(content); layoutParams=LinearLayout.LayoutParams(-1,px(106)) }
            show(scroll,line(action(if(t==null)"Вставить" else "Применить",true){
                if(!valid(e) || !prose || (t!=null && t!=e.snapshot())) {hidePanel();return@action}
                if(t==null) {
                    if(e.ic.getSelectedText(0)?.isNotEmpty()!=false)return@action say("Снимите выделение и повторите")
                    e.ic.commitText(b,1)
                } else if(!e.replace(t,a,b))return@action say("Текст изменился. Повторите проверку")
                remember(if(t==null)"" else a,b)
                pending=null;typed="";preview=null;afterKey()
                show(line(label("Применено"),action("Отменить",true){if(restore())hidePanel() else say("Текст изменился")}))
            },action("Оставить как есть"){hidePanel()}))
        }
    }
    private fun putEmoji(icon:String) {
        val e=io?:return
        if(!valid(e)||privateMode)return
        if(!e.ic.commitText(icon,1))return
        prepareEditor()
        if(canLearn){
            val key="recent.$profile"
            Store.set(key,(listOf(icon)+Store.string(key).split(' ')).distinct().take(40).joinToString(" "))
        }
        pending=null;typed="";undo=null;hidePanel();afterKey()
    }
    private fun emojis(query:String="",cat:String=""){
        if(privateMode)return
        val p=Store.predictor?:return say("Подготовка эмодзи…")
        if(emojiQuery==null)stopWork()
        emojiQuery=query
        configure()
        val recent=Store.string("recent.$profile").split(' ').filter { it.isNotEmpty() }
        val items=if(cat=="Недавние")recent else p.emojis(query.ifEmpty{cat})
        val tabs=track(action("×"){hidePanel();afterKey()},action("Недавние"){emojis("","Недавние")},
            *p.categories.map{action(it,it==cat){emojis("",it)}}.toTypedArray())
        val grid=GridView(this).apply {
            columnWidth=px(46);numColumns=GridView.AUTO_FIT
            layoutParams=LinearLayout.LayoutParams(-1,px(94))
            adapter=object:BaseAdapter(){
                override fun getCount()=items.size
                override fun getItem(position:Int)=items[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup):View=(convertView as? TextView?:label("",24)).apply{
                    text=items[position];gravity=Gravity.CENTER;setPadding(0,0,0,0);height=px(46)
                }
            }
            setOnItemClickListener{_,_,i,_->putEmoji(items[i])}
        }
        show(tabs,label(query.ifEmpty{cat.ifEmpty{"Поиск по буквам · RU / EN"}},13),grid)
    }
    private var recording:VoiceInput?=null
    private var take=0L
    private var live:LiveSpeech?=null
    private var cleanup:LiveCleanup?=null
    private var trail:RepairTrail?=null
    private var draft:VoiceDraft?=null
    private var lastSpoken=""
    private var voiceStatus:TextView?=null
    private fun voice(){
        val e=io?:return
        if(!prose || !valid(e) || recording!=null)return
        if(busy){if(waiting.size<50)waiting.addLast{voice()};return}
        stopWork()
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){launch("MicPermission");return}
        val streaming=Store.bool("streaming")
        val model=speechModel(streaming)
        val fallback=model.takeIf { Models.ready(it) }
        if(!streaming && fallback==null){
            show(line(label("Включите потоковый ввод или добавьте модель",13),action("Настройки"){launch("Home")}));return
        }
        val editor=VoiceDraft(e,VoiceDraft.deferFor(pkg,Store.string("voiceDelivery","auto")))
        if(editor.selected)return say("Снимите выделение перед диктовкой")
        generation++
        candidates.forEach {it.text="";it.contentDescription=null;it.setOnClickListener(null)}
        draft=editor
        val voiceMode=Store.string("punctuation","auto")
        val clean=Store.bool("removeFillers")
        val warm=if(voiceMode=="auto" && clean)prepareEditor() else null
        val neural=warm!=null
        trail=if(neural && Store.bool("fixRepairs"))RepairTrail() else null
        val fragments=Dictation.Fragments(voiceMode,clean && !neural)
        val lang=Store.string("language","auto")
        lastSpoken=""
        val id=++take
        val name=when(voiceMode){"auto"->"Авто";"manual"->"Вручную";else->"Буквально"}
        val batchName=if(model=="giga")"GigaAM v4 CTC" else "Whisper · "+lang.uppercase()
        val title=label("●  "+(if(streaming)"GigaAM v4 · RU + EN" else batchName)+" · "+name,13,0xff8f351d.toInt())
        if(editor.deferred)title.text="●  Диктовка · Вставка по кнопке «Готово»"
        val status=label(if(streaming)"Говорите…" else "Текст появится после паузы",16).apply {
            setPadding(px(10),0,px(10),px(3))
        }
        val viewport=ScrollView(this).apply {
            isFocusable=false
            isVerticalScrollBarEnabled=false
            addView(status)
            layoutParams=LinearLayout.LayoutParams(-1,status.lineHeight*2+px(8))
        }
        status.addOnLayoutChangeListener { _,_,_,_,bottom,_,_,_,old ->
            if(bottom!=old)viewport.scrollTo(0,(bottom-viewport.height).coerceAtLeast(0))
        }
        voiceStatus=status
        fun failure(reason:String) {
            if(id!=take)return
            cancelVoice()
            if(valid(e))say(reason)
        }
        val polish=if(warm!=null) LiveCleanup(warm,Store.bool("spaces"),
            onText={text,final->if(id==take)voiceText(e,editor,text,final)},
            onStatus={message->if(id==take)title.text=if(editor.deferred)"●  Панель · $message" else "●  $message"},
            onDone={if(id==take)completeVoice(e,editor)},
            onApproved=if(trail==null)null else {text,changes->
                if(id==take)voiceText(e,editor,text,true,changes)
            }) else null
        cleanup=polish
        val speech=LiveSpeech(applicationContext,streaming,voiceMode!="auto",fallback,lang,
            onText={text,final,seam-> if(id==take) {
                val part=fragments.next(text,final,seam,field.multi,Store.bool("cap"))
                if(polish!=null)polish.input(part,final) else voiceText(e,editor,part,final)
            }},
            onError=::failure,
            onDone={if(id==take){if(polish!=null)polish.finish() else completeVoice(e,editor)}},
            onFallback={if(id==take)title.text="●  Резерв · $batchName · по фразам"})
        live=speech
        polish?.start()
        val cap=VoiceInput(this,speech::partial,speech::complete,speech::finish,::failure)
        recording=cap
        show(title,viewport,line(action("Готово",true){
            if(id==take){title.text="Завершаю…";cap.finish()}
        },action("Отменить"){if(id==take){cancelVoice();hidePanel();afterKey()}}))
        // Hold only the visible IME window, including pauses and the final decode.
        // A manual screen lock still ends the input session.
        window?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try { cap.start() } catch (_: RuntimeException) { failure("Не удалось начать запись") }
    }
    private fun voiceCurrent(e:FieldIO,editor:VoiceDraft,checkPosition:Boolean=true):Boolean =
        valid(e) && prose && draft===editor &&
        checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED &&
        (!checkPosition || editor.current())

    private fun voiceText(e:FieldIO,editor:VoiceDraft,part:String,final:Boolean,approved:List<Repair> = emptyList()) {
        if(!voiceCurrent(e,editor,!editor.deferred)){cancelVoice();hidePanel();return}
        val left=editor.before
        val gap=SentenceBuffer.needsGap(left,part) && Store.bool("spaces")
        val source=if(gap)" $part" else part
        val changes=if(gap)approved.map{it.copy(start=it.start+1,end=it.end+1)} else approved
        val value=if(final)trail?.append(source,changes) ?: source else source
        val history=if(editor.deferred)editor.panelTail else lastSpoken.takeLast(100)
        voiceStatus?.text=(history+value).ifBlank{"Говорите…"}
        if(editor.deferred) {
            if(final && value.isNotEmpty() && editor.commit(value))lastSpoken=value.trimStart()
            return
        }
        if(!final){
            editor.show(value)
        } else if(value.isEmpty()){
            editor.cancel()
        } else if(editor.commit(value)){
            remember("",value)
            lastSpoken=value.trimStart()
            typed="";pending=null
        } else {
            val offer=voiceCurrent(e,editor)
            cancelVoice()
            if(!offer){hidePanel();return}
            show(label(value),line(action("Вставить",true){
                if(valid(e) && prose && editor.current() && e.ic.getSelectedText(0).isNullOrEmpty()){
                    e.ic.commitText(value,1)
                    afterKey()
                }
                hidePanel()
            },action("Закрыть"){hidePanel()}))
            return
        }
        if(!editor.current()){cancelVoice();hidePanel()}
    }
    private fun completeVoice(e:FieldIO,editor:VoiceDraft){
        val validEnd=voiceCurrent(e,editor)
        val empty=lastSpoken.isEmpty()
        val post=Store.bool("post",false) && !empty
        if(editor.deferred && !empty && validEnd){
            val inserted=editor.finishPanel()
            if(inserted==null){
                cancelVoice()
                say("Редактор не подтвердил вставку. Проверьте текст заметки.")
                return
            }
            typed="";pending=null
            remember("",inserted)
        }
        val choice=trail?.finish()
        cancelVoice();hidePanel()
        if(!validEnd)return
        afterKey()
        if(choice!=null && offerRepairs(e,choice,post))return
        if(post)compare("fix") else if(empty)say("Речь не распознана")
    }
    private fun offerRepairs(e:FieldIO,choice:RepairChoice,post:Boolean):Boolean {
        val at=e.snapshot()?:return false
        val old=choice.value
        if(!valid(e) || !prose || at.start!=at.end || at.selected.isNotEmpty() || !at.left.endsWith(old))return false
        preview=at
        fun current()=valid(e) && prose && preview==at && at==e.snapshot()
        fun update(index:Int?) {
            if(!current()){hidePanel();return}
            if(index==null)choice.toggleOriginal() else choice.toggle(index)
            val next=choice.value
            preview=null
            if(!e.replace(at,old,next)){say("Проверьте текст в поле");return}
            val after=e.snapshot()
            if(after==null || after.start!=at.start-old.length+next.length || !after.left.endsWith(next)){
                hidePanel();return
            }
            remember(old,next)
            afterKey()
            if(!offerRepairs(e,choice,post))hidePanel()
        }
        val header=line(label("Оговорки",14),action(if(choice.original)"Исправить" else "Как сказано"){update(null)},
            action("Оставить",true){val check=post && current();hidePanel();if(check)compare("fix")})
        val buttons=choice.changes.mapIndexed { i,change->
            val back=choice.usingEarlier(i)
            val title=if(back)"Выбрать "+change.after else "Вернуть "+change.before
            action(title){update(i)}.apply{contentDescription=if(back)"Исправить на "+change.after else title}
        }
        if(choice.original)show(header) else show(header,track(*buttons.toTypedArray()))
        return true
    }
    private fun cancelVoice(){
        take++
        val cap=recording
        recording=null
        if(cap!=null)window?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cap?.cancel()
        live?.close()
        live=null
        cleanup?.close()
        cleanup=null
        if(cap!=null)Native.cancel()
        val e=io
        if(e!=null && currentInputConnection===e.ic)draft?.cancel()
        draft=null;trail=null;lastSpoken="";voiceStatus=null
    }
    override fun onUpdateSelection(oldSelStart:Int,oldSelEnd:Int,newSelStart:Int,newSelEnd:Int,candidatesStart:Int,candidatesEnd:Int){
        super.onUpdateSelection(oldSelStart,oldSelEnd,newSelStart,newSelEnd,candidatesStart,candidatesEnd)
        val e=io?:return
        if(!active || privateMode || (oldSelStart==newSelStart && oldSelEnd==newSelEnd))return
        e.selectionChanged(newSelStart,newSelEnd)
        if(preview!=null && preview!=e.snapshot())stopWork()
        if(recording!=null && (currentInputConnection!==e.ic || draft?.current()!=true)){cancelVoice();hidePanel()}
        if(pending?.matches(e.anchor())==false){
            pending=null
            if(replacements!=null)hidePanel()
            if(recording==null)updateCandidates()
        }
    }
}
