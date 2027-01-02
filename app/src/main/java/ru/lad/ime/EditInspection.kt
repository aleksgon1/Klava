package ru.lad.ime

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One transient preview bound to the same verified selection as the apply button. */
internal class EditInspection(
    private val ctx: Context, private val source: String, private val proposal: String,
    kind: String, note: String
) {
    val view = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    var text = proposal
        private set
    private val wide = ctx.resources.configuration.screenWidthDp >= 560

    init {
        if (kind == "summary") summary()
        else {
            if (note.isNotBlank()) view.addView(ctx.label(note, 12))
            compare(kind == "layout")
        }
    }

    private fun excerpt(title: String, value: String, start: Int, end: Int, original: Boolean, height: Int): View {
        val prefix = "$title  ·  "
        val marked = SpannableString(prefix + value)
        val at = prefix.length + start
        if (end > start) {
            val color = if (original) 0xffffcec3.toInt() else 0xffaeebcb.toInt()
            marked.setSpan(BackgroundColorSpan(color), at, prefix.length + end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val item = ctx.label(marked, 14)
        return ScrollView(ctx).apply {
            addView(item)
            layoutParams = LinearLayout.LayoutParams(-1, ctx.px(height))
            // Scroll to the stored range, never to a search result for the same words.
            item.post {
                val layout = item.layout ?: return@post
                val line = layout.getLineForOffset(at)
                scrollTo(0, layout.getLineTop((line - 1).coerceAtLeast(0)))
            }
        }
    }

    private fun summary() {
        val refs = MeetingSummary.sources(source, proposal)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val list = ScrollView(ctx).apply {
            addView(body)
            layoutParams = LinearLayout.LayoutParams(-1, ctx.px(130))
        }
        view.addView(list)
        if (refs.isEmpty()) {
            body.addView(ctx.label(proposal))
            body.addView(ctx.label("Исходная запись", 12))
            body.addView(ctx.label(source, 14))
            return
        }
        body.addView(ctx.label("Итоги · Нажмите на фразу, чтобы сверить с записью", 12))
        refs.forEachIndexed { i, ref ->
            val quote = source.substring(ref.start, ref.end)
            val item = ctx.label("${i + 1}. $quote", 15, 0xff005e56.toInt()).apply {
                minHeight = ctx.px(42)
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(android.R.drawable.list_selector_background)
                contentDescription = "Показать в записи. $quote"
                setOnClickListener {
                    val scroll = list.scrollY
                    view.removeAllViews()
                    view.addView(ctx.line(ctx.action("‹ К итогам") {
                        view.removeAllViews()
                        view.addView(list)
                        list.post { list.scrollTo(0, scroll) }
                    }, ctx.label("Абзац ${ref.paragraph}", 13)))
                    view.addView(excerpt("Исходник", source, ref.start, ref.end, false, 112))
                }
            }
            body.addView(item)
        }
    }

    private fun compare(layout: Boolean) {
        val edits = EditChanges(source, proposal, layout)
        if (edits.changes.isEmpty()) {
            view.addView(excerpt("Текст", source, 0, 0, false, 108))
            return
        }
        var index = 0
        val count = edits.changes.size
        val counter = ctx.label("", 13).apply { gravity = Gravity.CENTER }
        val panes = LinearLayout(ctx).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        lateinit var toggle: TextView
        fun refresh() {
            val change = edits.changes[index]
            val mixed = edits.render(index)
            text = mixed.text
            val restored = edits.restored(index)
            counter.text = "${index + 1} / $count"
            toggle.text = if (restored) "Повторить" else "Вернуть"
            toggle.contentDescription = if (restored) "Снова применить эту правку" else "Вернуть исходный фрагмент"
            val height = if (wide) 96 else 62
            panes.removeAllViews()
            val left = excerpt("Было", source, change.start, change.end, true, height)
            val right = excerpt(if (restored) "Возвращено" else "Стало", text, mixed.start, mixed.end, false, height)
            for (pane in listOf(left, right)) {
                if (wide) panes.addView(pane, LinearLayout.LayoutParams(0, ctx.px(height), 1f))
                else panes.addView(pane)
            }
        }
        toggle = ctx.action("Вернуть") { edits.toggle(index); refresh() }
        val bar = LinearLayout(ctx)
        if (count > 1) {
            fun arrow(title: String, name: String, by: Int) {
                val item = ctx.action(title) { index = (index + count + by) % count; refresh() }
                item.contentDescription = name
                bar.addView(item, LinearLayout.LayoutParams(ctx.px(44), -2))
            }
            arrow("‹", "Предыдущая правка", -1)
            bar.addView(counter)
            arrow("›", "Следующая правка", 1)
        }
        bar.addView(toggle, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = ctx.px(5) })
        view.addView(panes)
        view.addView(bar)
        refresh()
    }
}
