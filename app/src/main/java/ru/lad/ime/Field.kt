package ru.lad.ime

import android.icu.text.BreakIterator
import android.text.InputType.*
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.util.Locale

data class Field(val kind:String="text",val locked:Boolean=false,val suggestions:Boolean=true,
    val learn:Boolean=true,val multi:Boolean=false,val signed:Boolean=false,val decimal:Boolean=false,
    val action:Int=EditorInfo.IME_ACTION_UNSPECIFIED,val enter:String="↵",val flags:Int=0) {
    // A browser's combined address/search bar may request URI or NO_SUGGESTIONS.
    // Neither requires disabling a gesture explicitly made by the user.
    internal val swipeable get() = !locked && (kind == "text" || kind == "url")
    internal val spaceBetweenWords get() = kind == "text" || action == EditorInfo.IME_ACTION_SEARCH
    companion object {
        fun read(info:EditorInfo):Field {
            val t=info.inputType
            val cls=t and TYPE_MASK_CLASS
            val v=t and TYPE_MASK_VARIATION
            val text=cls==TYPE_CLASS_TEXT
            val number=cls==TYPE_CLASS_NUMBER
            val pin=Regex("""(?iu)(?:^|[^\p{L}])(?:pin|otp|cvv|cvc|2fa|пароль|пин|код(?:а)?|одноразов[а-я]+|passcode|password|one.?time|verification.?code|sms.?code)(?:[^\p{L}]|$)""")
            val locked=(text && v in setOf(TYPE_TEXT_VARIATION_PASSWORD,TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
                (number && v==TYPE_NUMBER_VARIATION_PASSWORD) || pin.containsMatchIn(listOf(info.hintText,info.label,info.fieldName,info.privateImeOptions).joinToString(" ")) ||
                cls !in listOf(TYPE_CLASS_TEXT, TYPE_CLASS_NUMBER, TYPE_CLASS_PHONE,TYPE_CLASS_DATETIME)
            val kind=when {
                number || cls==TYPE_CLASS_DATETIME -> "number"
                cls==TYPE_CLASS_PHONE -> "phone"
                text && v in listOf(TYPE_TEXT_VARIATION_EMAIL_ADDRESS, TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) -> "email"
                text && v==TYPE_TEXT_VARIATION_URI -> "url"
                else -> "text"
            }
            val multi=text && t and TYPE_TEXT_FLAG_MULTI_LINE !=0
            val action=if(multi || info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION!=0) EditorInfo.IME_ACTION_NONE
                else if(info.actionLabel!=null) info.actionId else info.imeOptions and EditorInfo.IME_MASK_ACTION
            val label=if(multi) "↵" else info.actionLabel?.toString()?.take(8) ?: when(action){
                EditorInfo.IME_ACTION_SEARCH -> "Поиск"
                EditorInfo.IME_ACTION_NEXT -> "Далее"
                EditorInfo.IME_ACTION_PREVIOUS -> "Назад"
                EditorInfo.IME_ACTION_DONE -> "Готово"
                EditorInfo.IME_ACTION_GO -> "Перейти"
                EditorInfo.IME_ACTION_SEND -> "Отпр."
                else -> "↵"
            }
            val suggestions=kind=="text" && text && !locked && t and TYPE_TEXT_FLAG_NO_SUGGESTIONS==0
            return Field(kind,locked,suggestions,suggestions && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING==0,
                multi,number && t and TYPE_NUMBER_FLAG_SIGNED!=0,number && t and TYPE_NUMBER_FLAG_DECIMAL!=0,action,label,t)
        }
    }
}

data class Span(val session:Long,val start:Int,val end:Int,val left:String,val selected:String,val right:String) {
    fun segment():String = selected.ifEmpty{left}
}

/** An insertion point can be checked even when the editor hides absolute offsets.
 * Only a full Span is suitable for a subsequent selection or replacement. */
internal data class InputAnchor(
    val session: Long, val start: Int?, val left: String, val selected: String, val right: String,
    val selectionRevision: Long
) {
    fun span(): Span? = start?.let { Span(session, it, it + selected.length, left, selected, right) }

    fun matches(other: InputAnchor?): Boolean {
        if (other == null || session != other.session || selected != other.selected) return false
        if (start == null || other.start == null) {
            // Without a reliable offset even a move across identical text matters.
            return selectionRevision == other.selectionRevision && left == other.left && right == other.right
        }
        if (start != other.start) return false
        // Some editors vary their readback window. Compare the shared region.
        return (left.endsWith(other.left) || other.left.endsWith(left)) &&
            (right.startsWith(other.right) || other.right.startsWith(right))
    }
}
class FieldIO(val ic:InputConnection,val session:Long,initialStart:Int=-1,initialEnd:Int=-1) {
    private var revision = 0L
    private var reportedStart = minOf(initialStart, initialEnd)
    private var expectedCursor = -1
    private var reportedSelection = initialStart >= 0 && initialEnd >= 0 && initialStart != initialEnd
    internal fun selectionChanged(start:Int=-1,end:Int=-1) {
        // A delayed callback acknowledging the previous swipe is not a user
        // move. It may arrive while the next gesture is already being ranked.
        if (expectedCursor < 0 || start != expectedCursor || end != expectedCursor) revision++
        expectedCursor = -1
        reportedStart = minOf(start, end)
        reportedSelection = start >= 0 && end >= 0 && start != end
    }

    private fun readAnchor(fallback: Boolean): InputAnchor? = runCatching {
        val t = runCatching { ic.getSurroundingText(1030,128,0) }.getOrNull()
        if (t == null) {
            if (!fallback) return null
            val selection = runCatching { ic.getSelectedText(0) }.getOrNull() ?: ""
            if (selection.length > 4096 || (reportedSelection && selection.isEmpty())) return null
            val right = runCatching { ic.getTextAfterCursor(128,0) }.getOrNull()?.toString().orEmpty()
            return InputAnchor(session, null, before(), selection.toString(), right, revision)
        }
        val s = minOf(t.selectionStart,t.selectionEnd)
        val e = maxOf(t.selectionStart,t.selectionEnd)
        if (s < 0 || e > t.text.length || e - s > 4096) return null
        val start = if (t.offset >= 0 && t.offset <= Int.MAX_VALUE - e) t.offset + s else null
        InputAnchor(session, start, t.text.subSequence(0,s).toString(),
            t.text.subSequence(s,e).toString(), t.text.subSequence(e,t.text.length).toString(), revision)
    }.getOrNull()
    internal fun anchor() = readAnchor(true)
    // null means the input target changed, false means the editor rejected the commit.
    internal fun commitGesture(at:InputAnchor,value:String):Boolean? {
        if (!at.matches(anchor())) return null
        if (!ic.commitText(value, 1)) return false
        val start = at.start ?: reportedStart
        expectedCursor = if (start in 0..Int.MAX_VALUE-value.length) start + value.length else -1
        reportedStart = expectedCursor
        reportedSelection = false
        return true
    }
    fun snapshot(): Span? = readAnchor(false)?.span()
    fun before(n:Int=320)=runCatching { ic.getTextBeforeCursor(n,0)?.toString().orEmpty() }.getOrDefault("")
    fun key(k:Int) {
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,k))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP,k))
    }
    // Select only a verified range, then perform one replace. Never delete first.
    internal fun ownsTail(at:Span,text:String):Boolean = at.start==at.end && text.length<=at.start &&
        text.length<=32000 && if(text.length<=at.left.length)at.left.endsWith(text) else before(text.length)==text
    fun replace(at:Span,source:String,result:String):Boolean {
        if(at.session!=session || snapshot()!=at) return false
        val selected=at.selected.isNotEmpty()
        val start=if(selected) at.start else at.start-source.length
        if(start<0 || (if(selected) source!=at.selected else !ownsTail(at,source))) return false
        ic.beginBatchEdit()
        try {
            if(!selected && source.isNotEmpty()) {
                if(!ic.setSelection(start,at.end)) return false
                if(ic.getSelectedText(0)?.toString()!=source) {ic.setSelection(at.start,at.end);return false}
            }
            val ok=ic.commitText(result,1)
            if(!ok) ic.setSelection(at.start,at.end)
            return ok
        } finally { ic.endBatchEdit() }
    }
    fun delete() {
        val t=ic.getSelectedText(0)
        if(!t.isNullOrEmpty()){ic.commitText("",1);return}
        val b=before(512)
        if(b.isEmpty()) {key(KeyEvent.KEYCODE_DEL);return}
        val size=b.length-boundary(b,b.length,-1)
        if(size<=0 || !ic.deleteSurroundingText(size,0)) key(KeyEvent.KEYCODE_DEL)
    }
    fun move(delta:Int,anchor:Int?):Int? {
        val t=snapshot() ?: return null
        val current=if(anchor!=null && t.start!=t.end && anchor==t.end) t.start else t.end
        val pos=boundary(t.left+t.selected+t.right,t.left.length+current-t.start,delta)+t.start-t.left.length
        return if(ic.setSelection(anchor?:pos,pos)) pos else null
    }
    companion object {
        fun boundary(s:String,current:Int,delta:Int):Int {
            val iter=BreakIterator.getCharacterInstance(Locale.ROOT)
            iter.setText(s)
            var at=current
            repeat(kotlin.math.abs(delta).coerceAtMost(128)){
                val x=if(delta>0) iter.following(at) else iter.preceding(at)
                if(x==BreakIterator.DONE) return at
                at=x
            }
            return at
        }
    }
}
