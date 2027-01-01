package ru.lad.ime

/**
 * Only the current dictation belongs to us. Retain complete acoustic chunks within
 * the verified editor window, never text that was there before the mic was pressed.
 */
internal class RepairTrail {
    private data class Chunk(val source: String, val edits: List<Repair>, val cost: Int)
    private val chunks = ArrayDeque<Chunk>()
    private var length = 0

    fun append(part: String, changes: List<Repair>): String {
        if (part.isEmpty()) return part
        val visible = if (changes.isEmpty()) part else Repairs.render(part, changes, emptySet())
        // Leave room in FieldIO's 1030-unit snapshot for context and restoration.
        val cost = maxOf(part.length, visible.length)
        while (chunks.isNotEmpty() && length + cost > 900) {
            length -= chunks.removeFirst().cost
        }
        if (cost <= 900) {
            chunks.addLast(Chunk(part, changes, cost))
            length += cost
        }
        return visible
    }

    /** Only edits accepted by Qwen belong in the review. */
    fun finish(): RepairChoice? {
        val source = StringBuilder()
        val changes = mutableListOf<Repair>()
        for (chunk in chunks) {
            val offset = source.length
            chunk.edits.forEach { changes.add(it.copy(start = it.start + offset, end = it.end + offset)) }
            source.append(chunk.source)
        }
        return if (changes.isEmpty()) null else RepairChoice(source.toString(), changes)
    }
}

internal class RepairChoice(
    private val source: String, val changes: List<Repair>
) {
    private val reverted = mutableSetOf<Int>()
    var original = false
        private set
    val value get() = if (original) source else Repairs.render(source, changes, reverted)
    fun usingEarlier(index: Int) = index in reverted
    fun toggle(index: Int) {
        if (!reverted.add(index)) reverted.remove(index)
        original = false
    }
    fun toggleOriginal() { original = !original }
}
