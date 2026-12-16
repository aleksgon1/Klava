package ru.lad.ime

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Each pointer owns one recognizer. Once claimed, a gesture cannot become a tap. */
internal class KeysMotion(
    private val config: KeysConfig, val zone: Zone,
    val downX: Float, val downY: Float, private val dp: Float, private val slop: Float
) {
    enum class Phase { TAP, SWIPE, LANGUAGE, WAIT_UP, CURSOR, MIC, MENU, POPUP, REPEAT, WORDS, CANCELLED }
    var phase = Phase.TAP
        private set
    var holdEligible = !config.secure
        private set
    private var anchorX = downX
    private var anchorY = downY
    private var words = 0
    private val action = zone.key.value
    private val wordStep = max(slop, dp * 23)
    private val micWidth = min(dp * 34, zone.width * .28f)
    private val languageStep = max(slop, config.langDp * dp)
    private val swipeStep = max(slop, max(dp * 15, min(zone.width, zone.height) * .72f))

    fun hold() {
        if (!holdEligible || phase != Phase.TAP) return
        phase = when {
            action == ":del" -> Phase.REPEAT
            action == ":lang" || (action == "," && config.globe == "hidden") -> Phase.MENU
            action == ":space" && zone.hasMic && downX >= zone.right - micWidth -> Phase.MIC
            action == ":space" -> Phase.WAIT_UP
            zone.key.options.isNotEmpty() -> Phase.POPUP
            else -> Phase.TAP
        }
    }

    fun move(x: Float, y: Float): String? {
        val dx = x - downX
        val dy = y - downY
        val distance2 = dx * dx + dy * dy
        if (distance2 >= slop * slop) holdEligible = false
        if (config.secure) {
            if (distance2 > swipeStep * swipeStep && !zone.contains(x, y)) phase = Phase.CANCELLED
            return null
        }
        if (phase == Phase.TAP) {
            phase = when {
                action == ":space" && abs(dx) >= languageStep && abs(dx) >= abs(dy) -> Phase.LANGUAGE
                action == ":del" && dx <= -wordStep -> Phase.WORDS
                zone.key.letter && config.swipe && distance2 > swipeStep * swipeStep -> Phase.SWIPE
                action != ":space" && action != ":del" && distance2 > swipeStep * swipeStep
                    && !zone.contains(x, y) -> Phase.CANCELLED
                else -> Phase.TAP
            }
        }
        when (phase) {
            Phase.WORDS -> {
                val n = (-dx / wordStep).toInt().coerceIn(0, 80)
                if (n != words) {
                    words = n
                    return ":selectWords:$n"
                }
            }
            Phase.WAIT_UP -> if (-dy >= max(slop, 16 * dp)) {
                anchorX = x
                anchorY = y
                phase = Phase.CURSOR
            }
            Phase.CURSOR -> {
                val stepX = max(slop, dp * 13)
                val stepY = max(slop, dp * 24)
                val mx = (x - anchorX) / stepX
                val my = (y - anchorY) / stepY
                if (abs(mx) >= 1 && abs(mx) >= abs(my)) {
                    anchorX += mx.toInt() * stepX
                    anchorY = y
                    return ":cursor:${mx.toInt()}"
                }
                if (abs(my) >= 1) {
                    anchorY += my.toInt() * stepY
                    anchorX = x
                    return ":line:${my.toInt()}"
                }
            }
            else -> Unit
        }
        return null
    }

    fun finish(): String? = when (phase) {
        Phase.LANGUAGE -> ":lang"
        Phase.MIC -> ":mic"
        Phase.MENU -> ":menu"
        Phase.WORDS -> if (words > 0) ":deleteWords" else ":cancelWords"
        else -> null
    }

    fun cancel(): String? {
        val old = phase
        phase = Phase.CANCELLED
        return if (old == Phase.WORDS) ":cancelWords" else null
    }
}
