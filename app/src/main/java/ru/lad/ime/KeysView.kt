package ru.lad.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeProvider
import ru.lad.ime.KeysMotion.Phase
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

class KeysView(
    context: Context,
    val emit: (String) -> Unit,
    val onSwipe: (List<TracePoint>, Map<Char, Pair<Float, Float>>) -> Unit
) : View(context) {
    constructor(context: Context):this(context, {}, { _, _ -> })
    var prefer: (String, String) -> Boolean = { _, _ -> false }
    internal var onFlow: ((List<SwipePart>) -> Unit)? = null
    private val bias = TapBias()
    private val dp = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val painter = KeysPainter(context)
    private var config = KeysConfig()
    private var page = 0
    private var rows = KeysLayout.rows(config, page)
    private var zones = emptyList<Zone>()
    private var swipeGeometry = KeysSwipeGeometry(zones)
    private val unit get() = swipeGeometry.unit
    private var accessibleOptions = emptyList<Zone>()
    private val fingers = mutableMapOf<Int, Finger>()
    private val accessible = KeysAccessibility(
        this,
        { accessibleOptions.ifEmpty { zones } },
        { config },
        { z -> activate(z.key.value) },
        { z ->
            if (opensMenu(z)) activate(":menu")
            else if (z.key.options.isNotEmpty()) {
                accessibleOptions = options(z, true)
                refreshAccess()
            }
        }
    )

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isClickable = true
        isFocusable = false
    }

    fun configure(config: KeysConfig) {
        if (config.adapt && !config.secure) bias.load(Store.string("tapCounts"))
        val old = this.config
        if (old == config) return
        val caseOnly = old.copy(shift = config.shift, caps = config.caps) == config
        if (!caseOnly) {
            cancelGesture()
            if (old.ru != config.ru || old.kind != config.kind || old.secure != config.secure) page = 0
        }
        this.config = config
        updateKeys(caseOnly)
    }

    fun resetPage() {
        cancelGesture()
        if (page != 0) {
            page = 0
            updateKeys()
        }
    }

    private fun updateKeys(caseOnly: Boolean = false) {
        rows = KeysLayout.rows(config, page)
        if (!caseOnly) requestLayout()
        position()
        if (caseOnly) invalidate() else refreshAccess()
    }

    private fun position() {
        zones = KeysLayout.zones(config, rows, width.toFloat(), height.toFloat(), dp)
        swipeGeometry = KeysSwipeGeometry(zones)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED)
            resources.displayMetrics.widthPixels else MeasureSpec.getSize(widthMeasureSpec)
        val desiredHeight = (rows.size * config.rowDp.coerceIn(30, 84) * dp).roundToInt()
        setMeasuredDimension(resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cancelGesture()
        position()
        refreshAccess()
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) emit(":geometry")
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        super.onDetachedFromWindow()
    }

    private fun activate(action: String) {
        if (accessibleOptions.isNotEmpty()) {
            accessibleOptions = emptyList()
            refreshAccess()
        }
        when (action) {
            ":abc", ":123", ":more" -> {
                cancelGesture()
                page = when (action) {
                    ":abc" -> 0
                    ":123" -> 1
                    else -> if (page == 1) 2 else 1
                }
                updateKeys()
            }
            ":dismiss" -> Unit
            else -> emit(action)
        }
    }

    private fun options(z: Zone, accessibleMenu: Boolean = false): List<Zone> {
        val choices = z.key.options.map { Face(it) }.toMutableList()
        if (accessibleMenu) choices.add(Face(":dismiss", "×"))
        if (choices.isEmpty() || width < 1 || height < 1) return emptyList()
        val cell = min(45 * dp, (width - 6 * dp).coerceAtLeast(1f) / choices.size)
        val h = min(50 * dp, height * .3f)
        val start = (z.x - .5f * cell).coerceIn(3f * dp,
            (width - cell * choices.size - 3f * dp).coerceAtLeast(3f * dp))
        val top = if (z.top - h >= 2 * dp) z.top - h else z.bottom
        // The closest cell to the finger is always the default variant.
        val first = ((z.x - start) / cell).toInt().coerceIn(0, choices.lastIndex)
        val placed = MutableList(choices.size) { choices.first() }
        choices.indices.sortedBy { abs(it - first) }.forEachIndexed { i, j -> placed[j] = choices[i] }
        return placed.mapIndexed { i, face ->
            Zone(face, start + i * cell, top, start + (i + 1) * cell, top + h)
        }
    }

    private fun feedback(code: Int = HapticFeedbackConstants.KEYBOARD_TAP) {
        if (config.haptic) performHapticFeedback(code)
    }

    private fun opensMenu(z: Zone) = z.key.value == ":lang" ||
        (z.key.value == "," && config.globe == "hidden")

    /** A pointer owns its timer and stroke. Lifting a second finger never commits the first twice. */
    private inner class Finger(val id: Int, val index: Int, x: Float, y: Float, time: Long) : Runnable {
        val zone = zones[index]
        val motion = KeysMotion(config, zone, x, y, dp, slop)
        val stroke = if (!config.secure && config.swipe && zone.key.letter)
            arrayListOf(TracePoint(x / unit, y / unit, time)) else null
        val line = if (stroke != null && config.trail) Path().apply { moveTo(x, y) } else null
        var popup = emptyList<Zone>()
        var choice = -1
        var repeated = 0

        override fun run() {
            if (fingers[id] !== this || config.secure) return
            if (motion.phase == Phase.TAP) {
                motion.hold()
                if (motion.phase == Phase.TAP) return
                feedback(HapticFeedbackConstants.LONG_PRESS)
            }
            when (motion.phase) {
                Phase.REPEAT -> {
                    emit(":del")
                    repeated++
                    if (fingers[id] === this) postDelayed(this, (110L - 5 * repeated).coerceAtLeast(34L))
                }
                Phase.POPUP -> {
                    popup = options(zone)
                    choice = popup.indexOfFirst { it.key.value == zone.key.options.firstOrNull() }
                }
                else -> Unit
            }
            invalidate()
        }

        fun move(x: Float, y: Float, time: Long) {
            val old = motion.phase
            val cmd = motion.move(x, y)
            if (old == Phase.TAP && !motion.holdEligible) removeCallbacks(this)
            if (motion.phase == Phase.SWIPE || motion.phase == Phase.TAP) {
                if (stroke != null && stroke.size < 2048) {
                    stroke.add(TracePoint(x / unit, y / unit, time))
                    line?.lineTo(x, y)
                }
            }
            if (motion.phase == Phase.POPUP) {
                val before = choice
                // Staying in the original key accepts the primary variant. Anywhere outside
                // the key and the visible menu cancels without inserting a fallback glyph.
                choice = if (zone.contains(x, y))
                    popup.indexOfFirst { it.key.value == zone.key.options.firstOrNull() }
                else popup.indexOfFirst { it.contains(x, y) }
                if (before != choice && choice >= 0) feedback()
            }
            if (old != motion.phase && motion.phase in listOf(Phase.LANGUAGE, Phase.CURSOR)) feedback()
            if (cmd != null) emit(cmd)
        }

        fun up() {
            when (motion.phase) {
                Phase.TAP -> {
                    if (index !in zones.indices) return
                    val adjust = config.dynamic && !config.secure && config.kind == "text"
                    val value = KeysLayout.tap(zones, index, motion.downX, adjust, prefer)
                    val improved = if (adjust && config.adapt) {
                        val layout = config.mode + if (width / dp > 600f) "W" else "N"
                        bias.tap(zones, index, motion.downX, layout, android.os.SystemClock.uptimeMillis(),
                            value) { Store.set("tapCounts", it) }
                    } else value
                    activate(improved)
                }
                Phase.SWIPE -> if (stroke != null && !config.secure) {
                    val emitFlow = onFlow
                    val parts = if (emitFlow != null && config.flow) KeysFlow.split(stroke, zones, unit)
                        else listOf(stroke)
                    if (emitFlow != null && parts.size > 1) {
                        emitFlow(parts.map { SwipePart(it, swipeGeometry.centers(it)) })
                    } else {
                        val path = parts.single()
                        onSwipe(path, swipeGeometry.centers(path))
                    }
                }
                Phase.POPUP -> popup.getOrNull(choice)?.let { activate(it.key.value) }
                else -> motion.finish()?.let { activate(it) }
            }
        }
    }

    fun cancelGesture() {
        bias.reset()
        val pending = fingers.values.toList()
        fingers.clear()
        for (finger in pending) {
            removeCallbacks(finger)
            finger.motion.cancel()?.let { emit(it) }
        }
        if (accessibleOptions.isNotEmpty()) {
            accessibleOptions = emptyList()
            refreshAccess()
        }
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility") // The accessibility provider owns individual buttons.
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        val id = e.getPointerId(i)
        val x = e.getX(i)
        val y = e.getY(i)
        if (accessibleOptions.isNotEmpty()) {
            if (e.actionMasked == MotionEvent.ACTION_UP)
                activate(accessibleOptions.firstOrNull { it.contains(x, y) }?.key?.value ?: ":dismiss")
            if (e.actionMasked == MotionEvent.ACTION_CANCEL) cancelGesture()
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.actionMasked == MotionEvent.ACTION_DOWN && fingers.isNotEmpty()) cancelGesture()
                val index = zones.indexOfFirst { it.contains(x, y) }
                if (index >= 0) {
                    val finger = Finger(id, index, x, y, e.eventTime)
                    fingers[id] = finger
                    feedback()
                    if (!config.secure) postDelayed(finger, config.holdMs.coerceIn(150, 1500).toLong())
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (p in 0 until e.pointerCount) {
                    val finger = fingers[e.getPointerId(p)] ?: continue
                    for (h in 0 until e.historySize) {
                        finger.move(e.getHistoricalX(p, h), e.getHistoricalY(p, h), e.getHistoricalEventTime(h))
                    }
                    finger.move(e.getX(p), e.getY(p), e.eventTime)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val finger = fingers[id] ?: return true
                removeCallbacks(finger)
                if (Build.VERSION.SDK_INT >= 33 && e.flags and MotionEvent.FLAG_CANCELED != 0) {
                    fingers.remove(id)
                    finger.motion.cancel()?.let { emit(it) }
                } else {
                    finger.move(x, y, e.eventTime)
                    if (fingers.remove(id) === finger) finger.up()
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelGesture()
        }
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        painter.background(canvas)
        for ((i, z) in zones.withIndex()) {
            val down = !config.secure && fingers.values.any {
                it.index == i && it.motion.phase != Phase.SWIPE && it.motion.phase != Phase.CANCELLED
            }
            painter.key(canvas, z, config, down, accessible.focused == i + 1 && accessibleOptions.isEmpty())
        }
        if (config.secure) return
        for (finger in fingers.values) {
            when (finger.motion.phase) {
                Phase.POPUP -> painter.choices(canvas, finger.popup, finger.choice)
                Phase.SWIPE -> finger.line?.let { painter.trace(canvas, it, config.trailColor) }
                Phase.WAIT_UP -> painter.note(canvas, finger.zone, "↑  Курсор")
                Phase.CURSOR -> painter.note(canvas, finger.zone, "←  Курсор  →")
                Phase.LANGUAGE -> painter.note(canvas, finger.zone, if (config.ru) "English" else "Русский")
                Phase.MIC -> painter.note(canvas, finger.zone, "Отпустите для диктовки")
                Phase.MENU -> painter.note(canvas, finger.zone, "Открыть меню")
                else -> Unit
            }
        }
        if (accessibleOptions.isNotEmpty()) painter.choices(canvas, accessibleOptions, accessible.focused - 1)
    }

    private fun refreshAccess() {
        accessible.refresh()
        invalidate()
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = accessible

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        accessible.hover(event) || super.dispatchHoverEvent(event)
}
