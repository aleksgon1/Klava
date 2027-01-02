package ru.lad.ime

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.text.*
import android.text.style.BackgroundColorSpan
import android.view.*
import android.widget.*

internal fun Context.px(dp:Int)=(resources.displayMetrics.density*dp).toInt()
internal fun Context.label(s:CharSequence,sz:Int=15,ink:Int=0xff143735.toInt())=TextView(this).apply {
    text=s
    textSize=sz.toFloat()
    setTextColor(ink)
    setPadding(px(10),px(6),px(10),px(6))
}
internal fun Context.action(s:String,primary:Boolean=false,fn:()->Unit)=label(s,14,if(primary) Color.WHITE else 0xff005e56.toInt()).apply {
    minHeight=px(40)
    gravity=Gravity.CENTER
    isClickable=true
    isFocusable=false
    isSingleLine=true
    ellipsize=TextUtils.TruncateAt.END
    background=android.graphics.drawable.StateListDrawable().also { bg ->
        for((state,color) in listOf(intArrayOf(android.R.attr.state_pressed) to 0xff55ac9e.toInt(),
            intArrayOf() to if(primary) 0xff006d66.toInt() else 0xffe0efeb.toInt())) {
            bg.addState(state,GradientDrawable().apply {cornerRadius=px(12).toFloat();setColor(color)})
        }
    }
    setOnClickListener {fn()}
}
internal fun Context.line(vararg items:View)=LinearLayout(this).apply {
    items.forEach { addView(it,LinearLayout.LayoutParams(0,-2,1f).apply { setMargins(px(2),px(2),px(2),px(2)) }) }
}
internal fun Context.track(vararg items:View)=HorizontalScrollView(this).apply {
    isHorizontalScrollBarEnabled=false
    addView(LinearLayout(context).apply {
        items.forEach { addView(it,LinearLayout.LayoutParams(-2,-2).apply { setMargins(px(2),px(2),px(2),px(2)) }) }
    })
}
internal fun difference(a:String,b:String,new:Boolean):CharSequence {
    val s=if(new)b else a
    val t=if(new)a else b
    val res=SpannableString(s)
    if(s.length>1300 || t.length>1300) return res
    val dp=Array(s.length+1){ShortArray(t.length+1)}
    for(i in s.indices.reversed()) for(j in t.indices.reversed()) {
        dp[i][j]=if(s[i]==t[j]) (1+dp[i+1][j+1]).toShort() else maxOf(dp[i+1][j],dp[i][j+1])
    }
    var i=0
    var j=0
    while(i<s.length){
        if(j<t.length && s[i]==t[j]){i++;j++;continue}
        if(j<t.length && dp[i][j+1]>dp[i+1][j]){j++;continue}
        res.setSpan(BackgroundColorSpan(if(new) 0xffaeebcb.toInt() else 0xffffcec3.toInt()),i,i+1,33)
        i++
    }
    return res
}

class Reviser {
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var epoch=0
    private var running=false
    internal var editor:WarmEditor?=null
    fun cancel() {
        epoch++
        if(running) editor?.interrupt() ?: Native.cancel()
        running=false
        main.removeCallbacksAndMessages(null)
    }
    fun request(a:String,kind:String,instruction:String="",send:(String?,String)->Unit) {
        cancel()
        val writing=kind in Writing.actions && kind!="fix"
        val limit=if(kind=="summary" || kind=="layout")32000 else if(writing)5000 else 1000
        if(a.isBlank() || a.length>limit){ send(null,"Выделите от 1 до $limit символов");return }
        if(kind=="layout"){
            val fixed=LayoutSwitch.fix(a)
            send(fixed,if(fixed==a)"Изменений нет" else "")
            return
        }
        if(writing && !Models.ready("qwen")){send(null,"Добавьте Qwen в разделе «Модели»");return}
        val id=epoch
        running=true
        main.postDelayed({if(id==epoch){cancel();send(null,"Время вышло. Сократите фразу или повторите.")}},
            if(writing)120_000L else 15_000L)
        val warm=editor
        fun generate(prompt:String)=warm?.generate(prompt,680) ?: Engines.generate(prompt)
        (warm?.worker ?: Engines.worker).execute {
            if(epoch!=id)return@execute
            var note=""
            val v=runCatching {
                val names=Store.names()
                when(kind) {
                    "fix" -> if(Models.ready("qwen")){
                        val raw=Engines.corrected(generate(Revision.prompt(a)),names)
                        if(!Revision.safe(a,raw,names)){note="Небезопасная или пустая правка отклонена";null} else raw
                    } else { note="Базовые правила · Qwen не установлен"; Revision.local(a,names) }
                    "emoji" -> {
                        val p=Store.predictor
                        val plan=EmojiPlan(a)
                        val answer=if(Models.ready("qwen"))generate(plan.prompt()) else ""
                        if(p==null)a else plan.apply(answer,p.emojis(""),p::emojiHint)
                    }
                    else -> if(writing) {
                        if(kind=="summary")note="Ключевые фразы из записи. Проверьте, все ли решения учтены."
                        Writing.rewrite(a,kind,instruction) { prompt,limit ->
                            if(epoch!=id) "" else warm?.generate(prompt,limit) ?: Engines.generate(prompt)
                        }.also { if(it==null)note="Qwen не вернула полную правку. Попробуйте более короткий текст." }
                    } else Revision.caseOnly(a,kind,names)
                }
            }.getOrNull()
            main.post {
                if(epoch==id) {
                    running=false
                    main.removeCallbacksAndMessages(null)
                    send(v,when {v==a -> "Изменений нет";v==null && note.isEmpty()->"Не удалось получить результат";else->note})
                }
            }
        }
    }
}

class Trainer:Activity() {
    private val revise=Reviser()
    private lateinit var original:EditText
    private lateinit var result:EditText
    private lateinit var compare:LinearLayout
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        body.setOnApplyWindowInsetsListener { v,insets ->
            val b=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(px(14)+b.left,b.top+px(12),px(14)+b.right,b.bottom+px(10)); insets
        }
        body.addView(line(action("‹  Настройки"){finish()},action("Очистить"){clear()}))
        body.addView(label("Тренировка",28))
        body.addView(label("Исходник"))
        fun field(h:String)=EditText(this).apply {
            hint=h;minLines=2; isSaveEnabled=false; gravity=Gravity.TOP
            imeOptions=android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        original=field("Введите фразу для проверки")
        result=field("Здесь можно дописать свой вариант")
        compare=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        body.addView(original)
        body.addView(line(action("Исправить",true){trial("fix")},action("Регистр"){trial("case")},action("Emojify"){trial("emoji")}))
        body.addView(compare)
        body.addView(label("Итог после правки"))
        body.addView(result)
        original.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){revise.cancel();compare.removeAllViews()}
            override fun afterTextChanged(s:Editable?){}
        })
        setContentView(ScrollView(this).apply {addView(body)})
    }
    private fun trial(mode:String) {
        val a=original.text.toString()
        compare.removeAllViews()
        compare.addView(action("Обработка…   Отменить"){revise.cancel();compare.removeAllViews()})
        revise.request(a,mode) { b,note ->
            compare.removeAllViews()
            if(note.isNotEmpty())compare.addView(label(note))
            if(b!=null) {
                compare.addView(label(difference(a,b,false)))
                compare.addView(label("Предложение",13))
                compare.addView(label(difference(a,b,true),18))
                compare.addView(line(action("Применить",true){result.setText(b)},action("Оставить как есть"){result.setText(a)}))
                result.setText(a)
            }
        }
    }
    private fun clear(){revise.cancel();original.setText("");result.setText("");compare.removeAllViews()}
    override fun onStop(){clear();super.onStop()}
}
