package ru.lad.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import kotlin.math.min

internal class KeysPainter(context: Context) {
    private val resources = context.resources
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val path = Path()

    private var dark = false
    private var ink = 0
    private var muted = 0
    private var surface = 0
    private var control = 0
    private var pressed = 0
    private var accent = 0
    private var onAccent = 0

    fun background(canvas: Canvas) {
        dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        ink = if (dark) 0xFFF2FAF9.toInt() else 0xFF162C32.toInt()
        muted = if (dark) 0xFFBDCFD0.toInt() else 0xFF425E63.toInt()
        surface = if (dark) 0xFF2A3B40.toInt() else 0xFFFEFFFF.toInt()
        control = if (dark) 0xFF344C50.toInt() else 0xFFCDDEDF.toInt()
        pressed = if (dark) 0xFF416E6A.toInt() else 0xFFA6E7DF.toInt()
        accent = if (dark) 0xFF79DCD0.toInt() else 0xFF006D66.toInt()
        onAccent = if (dark) 0xFF073733.toInt() else 0xFFFFFFFF.toInt()
        canvas.drawColor(if (dark) 0xFF142123.toInt() else 0xFFE6EEEF.toInt())
    }

    private fun text(canvas: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
                     available: Float, bold: Boolean = false) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.typeface = if (bold) medium else Typeface.DEFAULT
        paint.textSize = size
        val w = paint.measureText(s)
        if (w > available && available > 0) paint.textSize = size * available / w
        canvas.drawText(s, x, y - (paint.ascent() + paint.descent()) * .5f, paint)
    }

    private fun stroke(color: Int, width: Float) {
        paint.style = Paint.Style.STROKE
        paint.color = color
        paint.strokeWidth = width
    }

    private fun icon(canvas: Canvas, name: String, x: Float, y: Float, unit: Float, color: Int,
                     caps: Boolean = false) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(unit, unit)
        stroke(color, 1.8f)
        path.rewind()
        when (name) {
            ":shift" -> {
                if (caps) canvas.translate(0f, -1.5f)
                path.moveTo(0f, -9f)
                path.lineTo(9f, 0f)
                path.lineTo(4.5f, 0f)
                path.lineTo(4.5f, 7f)
                path.lineTo(-4.5f, 7f)
                path.lineTo(-4.5f, 0f)
                path.lineTo(-9f, 0f)
                path.close()
                canvas.drawPath(path, paint)
                if (caps) canvas.drawLine(-5f, 11f, 5f, 11f, paint)
            }
            ":del" -> {
                path.moveTo(-10f, 0f)
                path.lineTo(-4f, -7.5f)
                path.lineTo(8f, -7.5f)
                path.quadTo(10f, -7.5f, 10f, -5.5f)
                path.lineTo(10f, 5.5f)
                path.quadTo(10f, 7.5f, 8f, 7.5f)
                path.lineTo(-4f, 7.5f)
                path.close()
                canvas.drawPath(path, paint)
                canvas.drawLine(-1f, -3f, 5f, 3f, paint)
                canvas.drawLine(-1f, 3f, 5f, -3f, paint)
            }
            ":lang" -> {
                paint.strokeWidth = 1.55f
                canvas.drawCircle(0f, 0f, 9f, paint)
                canvas.drawOval(-4.2f, -9f, 4.2f, 9f, paint)
                canvas.drawLine(-8.6f, 0f, 8.6f, 0f, paint)
            }
            ":mic" -> {
                canvas.drawRoundRect(-3.1f, -9f, 3.1f, 2.8f, 3f, 3f, paint)
                canvas.drawArc(-6.4f, -6.2f, 6.4f, 6f, 0f, 180f, false, paint)
                canvas.drawLine(0f, 6f, 0f, 9f, paint)
                canvas.drawLine(-3f, 9f, 3f, 9f, paint)
            }
            ":enter" -> {
                path.moveTo(8f, -7f)
                path.lineTo(8f, 2f)
                path.lineTo(-8f, 2f)
                path.moveTo(-3f, -3f)
                path.lineTo(-8f, 2f)
                path.lineTo(-3f, 7f)
                canvas.drawPath(path, paint)
            }
        }
        canvas.restore()
    }

    fun key(canvas: Canvas, z: Zone, c: KeysConfig, down: Boolean, focus: Boolean) {
        val value = z.key.value
        val inset = min(2.3f * d, z.width * .068f)
        val left = z.left + inset
        val right = z.right - inset
        val top = z.top + 2.7f * d
        val bottom = z.bottom - 3.2f * d
        val avail = (right - left - 4 * d).coerceAtLeast(1f)
        val height = (bottom - top).coerceAtLeast(1f)
        val radius = min(9.5f * d, min(height, z.width) * .25f)
        val special = value == ":enter" || (value == ":shift" && c.upper)
        val active = special && !down
        val fg = if (active) onAccent else ink

        paint.style = Paint.Style.FILL
        paint.color = if (dark) 0xCC071719.toInt() else 0x33213D41
        canvas.drawRoundRect(left, top + d, right, bottom + d, radius, radius, paint)
        paint.color = when {
            down -> pressed
            active -> accent
            z.key.command && value != ":space" -> control
            else -> surface
        }
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        if (focus) {
            stroke(if (active) ink else accent, d * 2.4f)
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        }
        val size = min(d, min(avail, height) / 25f)
        when {
            value == ":space" -> {
                text(canvas, z.key.title, z.x, z.y, min(15f * d, height * .5f), muted,
                    if (z.hasMic) avail * .45f else avail, true)
                if (z.hasMic) {
                    icon(canvas, ":mic", right - min(16f * d, avail * .13f), z.y,
                        min(.77f * size, avail / 92f), muted)
                }
            }
            value == ":shift" || value == ":del" || value == ":lang" ||
                (value == ":enter" && z.key.title == "↵") ->
                icon(canvas, value, z.x, z.y, size, fg, c.caps)
            z.key.command -> text(canvas, z.key.title, z.x, z.y, min(16f * d, height * .48f),
                fg, avail, true)
            else -> {
                val hint = if (c.hints && !c.secure && !c.pad && height > 32 * d)
                    z.key.options.firstOrNull() else null
                val font = if (c.pad) 25f else if (z.key.digit) 19f else 22f
                text(canvas, z.key.title, z.x, z.y + if (hint != null) 2.7f * d else 0f,
                    min(font * d, height * .64f), fg, avail)
                if (hint != null) {
                    text(canvas, hint, right - 6.8f * d, top + 6.9f * d, 10f * d,
                        muted, min(10f * d, avail))
                }
            }
        }
    }

    fun trace(canvas: Canvas, line: Path, color: Int) {
        stroke(color, d * 4.8f)
        paint.alpha = 181
        canvas.drawPath(line, paint)
    }

    fun choices(canvas: Canvas, items: List<Zone>, selected: Int) {
        if (items.isEmpty()) return
        val a = items.first()
        val b = items.last()
        paint.style = Paint.Style.FILL
        paint.color = if (dark) 0xFF43565B.toInt() else 0xFFE9F8F7.toInt()
        canvas.drawRoundRect(a.left, a.top, b.right, b.bottom, 10f * d, 10f * d, paint)
        stroke(accent, 1.4f * d)
        canvas.drawRoundRect(a.left, a.top, b.right, b.bottom, 10f * d, 10f * d, paint)
        for ((index, z) in items.withIndex()) {
            if (index == selected) {
                paint.style = Paint.Style.FILL
                paint.color = accent
                canvas.drawRoundRect(z.left + d, z.top + d, z.right - d, z.bottom - d,
                    9f * d, 9f * d, paint)
            }
            text(canvas, z.key.title, z.x, z.y, 22f * d,
                if (index == selected) onAccent else ink, z.width - d * 5f)
        }
    }

    fun note(canvas: Canvas, z: Zone, label: String) {
        val width = min(176f * d, canvas.width - 6f * d)
        val left = (z.x - width / 2).coerceIn(2f * d, canvas.width - width - 2f * d)
        val y = z.top - d * 20
        paint.color = accent
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(left, y - 17f * d, left + width, y + 17f * d, 12 * d, 12 * d, paint)
        text(canvas, label, left + width / 2, y, 14f * d, onAccent, width - 12f * d, true)
    }
}
