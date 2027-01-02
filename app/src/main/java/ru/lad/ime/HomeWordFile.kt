@file:Suppress("DEPRECATION", "SetTextI18n")

package ru.lad.ime

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val OPEN_WORDS = 73
internal const val SAVE_WORDS = 74

internal fun Home.transferWords() {
    dialog().setTitle("Перенос словаря")
        .setMessage("В обычный файл TXT попадут только выбранные слова, добавленные вручную. " +
            "Изученные слова, замены, фразы и данные касаний останутся на устройстве.")
        .setNeutralButton("Отмена", null)
        .setNegativeButton("Импорт") { _, _ -> pickWords(null) }
        .setPositiveButton("Экспорт") { _, _ ->
            val words = WordFile.exportable(Store.entries)
            if (words.isEmpty()) {
                notice("Сначала добавьте слово вручную.")
            } else {
                val seen = hashSetOf<String>()
                val checked = BooleanArray(words.size) { seen.add(words[it].lowercase()) }
                selectWords("Слова для экспорта", words.toTypedArray(), checked, "Сохранить") { indices ->
                    val chosen = indices.map { words[it] }
                    if (chosen.distinctBy { it.lowercase() }.size != chosen.size) {
                        notice("Оставьте одно написание каждого слова.")
                        false
                    } else {
                        pickWords(chosen)
                        true
                    }
                }
            }
        }.show()
}

private fun Home.selectWords(title: String, rows: Array<String>, selected: BooleanArray,
                             verb: String, submit: (List<Int>) -> Boolean) {
    var update: () -> Unit = {}
    val panel = dialog().setTitle(title)
        .setMultiChoiceItems(rows, selected) { _, index, checked ->
            selected[index] = checked
            update()
        }
        .setNegativeButton("Отмена", null).setPositiveButton(verb, null).create()
    panel.setOnShowListener {
        val action = panel.getButton(AlertDialog.BUTTON_POSITIVE)
        update = {
            val count = selected.count { it }
            action.text = "$verb · $count"
            action.isEnabled = count in 1..WordFile.MAX_WORDS
        }
        update()
        action.setOnClickListener {
            if (submit(selected.indices.filter { selected[it] })) panel.dismiss()
        }
    }
    panel.show()
}

private fun Home.pickWords(words: List<String>?) {
    val save = words != null
    val pick = Intent(if (save) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        type = if (save) "text/plain" else "*/*"
        if (save) putExtra(Intent.EXTRA_TITLE, "Klavdia-words.txt")
    }
    files.pendingWords = words
    runCatching { startActivityForResult(pick, if (save) SAVE_WORDS else OPEN_WORDS) }
        .onFailure {
            files.pendingWords = null
            notice("Не удалось открыть выбор файлов Android.")
        }
}

internal fun Home.wordFileResult(request: Int, uri: Uri?) {
    val pending = files.pendingWords
    files.pendingWords = null
    if (uri == null) return
    if (uri.scheme != "content") {
        notice("Выберите локальный файл через приложение «Файлы».")
        return
    }
    uiScope.launch {
        Store.ready.await()
        try {
            if (request == SAVE_WORDS) {
                val selected = pending ?: return@launch notice("Снова выберите слова для экспорта.")
                withContext(Dispatchers.IO) {
                    check(WordFile.exportable(Store.entries).toSet().containsAll(selected))
                    val bytes = WordFile.encode(selected)
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
                notice("Сохранено слов — " + selected.size)
            } else {
                val words = withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openInputStream(uri)).use { WordFile.decode(it) }
                }
                if (isDestroyed || isFinishing) return@launch
                val changes = WordFile.preview(words, Store.entries)
                if (changes.isEmpty()) {
                    notice("Все слова уже есть в словаре.")
                    return@launch
                }
                val rows = changes.map { c ->
                    val note = if (c.previous.isEmpty()) "Новое слово"
                        else "Заменит " + c.previous.joinToString { "«" + it.word + "»" }
                    c.next.word + "  ·  " + note
                }.toTypedArray()
                val checked = BooleanArray(changes.size) { changes[it].previous.isEmpty() }
                val same = words.size - changes.size
                val title = if (same > 0) "Импорт · уже есть $same" else "Слова для импорта"
                selectWords(title, rows, checked, "Импорт") { indices ->
                    val chosen = indices.map { changes[it] }
                    Store.importWords(chosen) { success ->
                        if (!isDestroyed && !isFinishing) {
                            if (section == Section.DICTIONARY) show(section, keepScroll = true)
                            notice(if (success) "Импортировано слов — " + chosen.size
                                   else "Не удалось обновить словарь. Повторите импорт.")
                        }
                    }
                    true
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            notice(if (request == SAVE_WORDS) "Не удалось сохранить файл. Повторите экспорт."
                else "Проверьте файл словаря Клавдии. Максимум 2 048 слов, 256 КБ.")
        }
    }
}
