package ru.lad.ime

/** No references to editors, activities, model instances or microphone buffers. */
internal data class VoiceField(
    val pkg: String, val uid: Int, val pid: Int, val id: Int, val name: String?, val type: Int
)

internal class VoicePause(
    private val field: VoiceField, private val at: Span, private val time: Long,
    val text: String, val deferred: Boolean, val style: String, val automatic: Boolean,
    val sameSessionOnly: Boolean
) {
    companion object { const val TTL = 300_000L }

    fun accepts(target: VoiceField?, now: Span?, elapsed: Long): Boolean {
        if (target != field || elapsed - time !in 0L until TTL || now == null ||
            at.start != at.end || now.copy(session = at.session) != at || at.selected.isNotEmpty()) return false
        if (now.session == at.session) return true
        // After a reconnect require identifiable surroundings as well as the client.
        // Never restore into an anonymous empty field, e.g. another chat in the same app.
        if (sameSessionOnly || field.uid < 0 || field.pid <= 0 || field.pkg.isBlank()) return false
        if (at.left.isEmpty() && at.right.isEmpty()) return false
        return field.id > 0 || !field.name.isNullOrBlank()
    }
}
