package ru.lad.ime

import android.content.Context
import android.graphics.*
import android.graphics.drawable.*
import android.view.View
import android.widget.ImageButton

internal fun Context.iconButton(id:String,name:String,dark:Boolean,action:()->Unit):View {
    val ink=if(dark)0xffb5e7e0.toInt() else 0xff22554f.toInt()
    val symbol=object:Drawable(){
        private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=ink;style=Paint.Style.STROKE;strokeWidth=1.85f
            strokeJoin=Paint.Join.ROUND;strokeCap=Paint.Cap.ROUND
        }
        override fun draw(c:Canvas){
            val scale=minOf(bounds.width(),bounds.height())/24f
            c.save()
            c.translate(bounds.exactCenterX(),bounds.exactCenterY())
            c.scale(scale,scale);c.translate(-12f,-12f)
            fun dot(x:Float,y:Float,r:Float=1.15f) {
                p.style=Paint.Style.FILL;c.drawCircle(x,y,r,p);p.style=Paint.Style.STROKE
            }
            when(id){
                "mic" -> {
                    c.drawRoundRect(8.5f,2f,15.5f,14.5f,3.5f,3.5f,p)
                    c.drawArc(5f,4f,19f,18f,0f,180f,false,p)
                    c.drawLine(12f,18f,12f,22f,p);c.drawLine(9f,22f,15f,22f,p)
                }
                "edit" -> {
                    c.drawPath(Path().apply {
                        moveTo(3f,20f);lineTo(4.2f,15f);lineTo(16.6f,2.6f)
                        quadTo(17.4f,1.8f,18.4f,2.6f);lineTo(21f,5.2f)
                        quadTo(21.8f,6.1f,21f,6.9f);lineTo(8.5f,19f);close()
                        moveTo(14.5f,5f);lineTo(18.6f,9f)
                    },p)
                    c.drawLine(12f,20.5f,21f,20.5f,p)
                }
                "emoji" -> {
                    c.drawCircle(12f,12f,9.25f,p)
                    dot(8.5f,10f);dot(15.5f,10f)
                    c.drawArc(7.7f,8.5f,16.3f,16.7f,28f,124f,false,p)
                }
                "lock" -> {
                    c.drawRoundRect(4.5f,10f,19.5f,21.5f,2.5f,2.5f,p)
                    c.drawArc(7.5f,2f,16.5f,11f,180f,180f,false,p)
                    for(x in listOf(7.5f,16.5f))c.drawLine(x,6.5f,x,10f,p)
                    c.drawLine(12f,14.7f,12f,17.1f,p)
                }
                else -> for(x in listOf(5f,12f,19f))dot(x,12f,1.65f)
            }
            c.restore()
        }
        override fun setAlpha(alpha:Int){p.alpha=alpha}
        override fun setColorFilter(filter:ColorFilter?){p.colorFilter=filter}
        @Deprecated("Android Drawable") override fun getOpacity()=PixelFormat.TRANSLUCENT
        override fun getIntrinsicHeight()=px(22)
        override fun getIntrinsicWidth()=px(22)
    }
    return ImageButton(this).apply {
        setPadding(0,0,0,0); contentDescription=name
        background=StateListDrawable().apply{
            addState(intArrayOf(android.R.attr.state_pressed),ColorDrawable(if(dark)0xff395655.toInt() else 0xffc3ddd8.toInt()))
            addState(intArrayOf(),ColorDrawable(Color.TRANSPARENT))
        }
        setImageDrawable(symbol)
        setOnClickListener{ action() }
    }
}
