package ru.lad.ime

/** Existing space below the IME counts toward the reserved area. Never pad twice. */
internal object NavigationRoom {
    const val DEFAULT_DP = 52
    const val MAX_DP = 88

    fun padding(system: Int, minimum: Int, frameBottom: Int, viewBottom: Int): Int {
        val external = (frameBottom - viewBottom).coerceAtLeast(0)
        return (maxOf(system, minimum) - external).coerceAtLeast(0)
    }
}
