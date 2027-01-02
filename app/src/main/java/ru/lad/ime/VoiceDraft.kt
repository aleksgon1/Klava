package ru.lad.ime

/** One editor session. The IME checks focus and session identity before calling on the UI thread. */
class VoiceDraft(private val field: FieldIO, val deferred: Boolean = false) {
    companion object {
        fun deferFor(pkg: String, delivery: String) = when (delivery) {
            "panel" -> true
            "inline" -> false
            else -> pkg == "com.hihonor.notepad" || pkg == "com.huawei.notepad"
        }
    }
    private val ic = field.ic
    private var confirmed = field.snapshot()
    private var expected = confirmed
    private val fallbackLeft = if (deferred && confirmed == null) field.before(96) else ""
    private val buffer = StringBuilder()
    private var partial = ""
    private var stale = false
    private var panelOnly = confirmed == null
    private var editing = false

    val before: String get() = if (deferred && buffer.isNotEmpty()) buffer.last().toString()
        else confirmed?.left ?: fallbackLeft
    val panelTail: String get() = buffer.substring((buffer.length - 240).coerceAtLeast(0))
    val selected = confirmed?.selected?.isNotEmpty() ?: hasSelection()

    // Detach the last visible hypothesis without deleting or committing it again.
    // A reconnect is allowed only when the new connection reports this exact span.
    internal fun freeze(): Pair<Span, String>? {
        val at = expected ?: return null
        if (selected || stale || editing) return null
        val visible = partial
        partial = ""
        return at to visible
    }

    private fun hasSelection() =
        runCatching { !ic.getSelectedText(0).isNullOrEmpty() }.getOrDefault(true)

    fun current(): Boolean {
        if (stale || selected) return false
        if (!editing && (field.snapshot() != expected || expected == null &&
                (hasSelection() || deferred && fallbackLeft != field.before(96)))) stale = true
        return !stale
    }

    /** A false result with current() still true means the preview belongs in the keyboard panel. */
    fun show(value: String): Boolean {
        if (deferred) return false
        // Keep the whole draft and some of its left context within FieldIO's 1030 UTF-16 units.
        if (value.isBlank() || value.length > 900 || panelOnly) {
            cancel()
            return false
        }
        if (value == partial) return current()
        if (replace(value, composing = true)) return true
        panelOnly = true
        cancel()
        return false
    }

    fun commit(value: String): Boolean {
        // An acoustic pause confirms just this segment. Rich note editors should
        // receive no composing span, selection change or intermediate commit.
        if (deferred) {
            if (stale || selected) return false
            buffer.append(value)
            return true
        }
        if (replace(value, composing = false)) return true
        cancel()
        return false
    }

    /** Consumed once, even if an editor gives an ambiguous acknowledgement. */
    fun finishPanel(format:(String)->String = {it}): String? {
        if (!deferred || buffer.isEmpty() || editing || !current()) return null
        val value = format(buffer.toString())
        buffer.clear()
        if (value.isEmpty()) return ""
        editing = true
        return try {
            if (hasSelection()) null else value.takeIf {
                runCatching { ic.commitText(it, 1) }.getOrDefault(false)
            }
        } finally {
            editing = false
            stale = true
        }
    }

    fun cancel() {
        if (deferred) {
            buffer.clear()
            stale = true
            return
        }
        if (partial.isEmpty() || stale || editing) return
        if (!replace("", composing = false) && !replace("", composing = true)) stale = true
    }

    private fun replace(value: String, composing: Boolean): Boolean {
        val base = confirmed ?: return false
        val at = expected ?: return false
        if (editing || !current()) return false
        editing = true
        try {
            // Some editors drop composing spans between updates. Select the exact old draft
            // in a batch so a revised hypothesis cannot be appended as a second copy.
            runCatching {
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    if (field.snapshot() != at) return@runCatching
                    if (partial.isNotEmpty()) {
                        ic.setSelection(base.start, at.end)
                        if (!ownsSelection(base, at)) return@runCatching
                    }
                    if (composing) {
                        ic.setComposingText(value, 1)
                        if (value.isEmpty()) ic.finishComposingText()
                    } else ic.commitText(value, 1)
                } finally {
                    ic.endBatchEdit()
                }
            }
            // InputConnection can acknowledge a queued edit even when the editor ignores it.
            var after = field.snapshot()
            if (partial.isNotEmpty() && ownsSelection(base, at, after)) {
                runCatching { ic.setSelection(at.end, at.end) }
                after = field.snapshot()
            }
            if (after == null || !matches(base, value, after)) {
                if (after != at) stale = true
                return false
            }
            expected = after
            if (composing && value.isNotEmpty()) {
                partial = value
            } else {
                confirmed = after
                partial = ""
            }
            return true
        } finally {
            editing = false
        }
    }

    private fun ownsSelection(base: Span, at: Span, seen: Span? = field.snapshot()): Boolean =
        seen == base.copy(end = at.end, selected = partial)

    private fun matches(base: Span, value: String, after: Span): Boolean {
        if (after.start != base.start + value.length || after.end != after.start ||
            after.right != base.right) return false
        if (after.left.length < minOf(value.length, 1030)) return false
        return (base.left + value).endsWith(after.left)
    }
}
