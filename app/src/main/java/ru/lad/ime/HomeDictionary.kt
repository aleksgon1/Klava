package ru.lad.ime

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.provider.Settings
import android.provider.UserDictionary
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private fun profileName(scope: String) = when (scope) {
    "chat" -> "Чат"
    "work" -> "Работа"
    "code" -> "Код"
    "private" -> "Приватно"
    "manual" -> "Добавлено вручную"
    else -> "Обычный"
}

private fun Home.androidDictionary() = openSystem(Settings.ACTION_USER_DICTIONARY_SETTINGS)

private fun Home.sendToAndroid(e: Entry) {
    val locale = Locale.forLanguageTag(if (e.ru) "ru-RU" else "en-US")
    if (!enabled()) {
        confirm("Включите Клавдию", "Слово останется в личном словаре. Для записи в системный словарь включите клавиатуру.",
            "Настройки") { openSystem(Settings.ACTION_INPUT_METHOD_SETTINGS) }
        return
    }
    uiScope.launch {
        val found = withContext(Dispatchers.IO) {
            runCatching {
                UserDictionary.Words.addWord(applicationContext, e.word, 128, null, locale)
                contentResolver.query(UserDictionary.Words.CONTENT_URI,
                    arrayOf(UserDictionary.Words.LOCALE), UserDictionary.Words.WORD + " = ?",
                    arrayOf(e.word), null)?.use { c ->
                    var seen = false
                    while (c.moveToNext()) {
                        val language = c.getString(0)?.replace('_', '-')
                        if (language.equals(locale.toLanguageTag(), ignoreCase = true)) seen = true
                    }
                    seen
                } == true
            }.getOrDefault(false)
        }
        if (isFinishing || isDestroyed) return@launch
        val text = if (found) "Слово найдено в системном словаре для ${locale.toLanguageTag()}. Поддержка зависит от клавиатуры."
            else "Android не подтвердил запись. Слово осталось в словаре Клавдии. На некоторых устройствах системный словарь закрыт для записи или проверки."
        dialog().setTitle("Словарь Android").setMessage(text).setPositiveButton("Готово", null)
            .setNeutralButton("Открыть настройки") { _, _ -> androidDictionary() }.show()
    }
}

private fun Home.editEntry(old: Entry?, refresh: () -> Unit) {
    val field = input("Слово")
    field.setText(old?.word.orEmpty())
    field.setSelection(field.text.length)
    val lang = RadioGroup(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for ((id, name) in listOf(101 to "Русский", 102 to "English")) {
            addView(RadioButton(this@editEntry).apply {
                this.id = id
                text = name
                minHeight = dp(46)
                buttonTintList = ColorStateList.valueOf(accent)
                setTextColor(ink)
                isSaveEnabled = false
            }, RadioGroup.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        check(if (old?.ru != false) 101 else 102)
    }
    val box = column(18).apply {
        addView(field, params())
        addView(lang, params(6))
        if (old != null && old.scope != "manual")
            addView(label("После правки это слово станет личной записью для всех профилей.", 14, muted), params(6))
    }
    val panel = dialog().setTitle(if (old == null) "Новое слово" else "Изменить слово")
        .setView(box).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create()
    panel.setOnShowListener {
        panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val word = field.text.toString().trim()
            val ru = lang.checkedRadioButtonId == 101
            val alphabet = if (ru) "[А-Яа-яЁё]" else "[A-Za-z]"
            if (word.length !in 1..48 || !Regex("$alphabet+(?:[-’']$alphabet+)*").matches(word)) {
                field.error = "Введите одно слово на выбранном языке, до 48 букв. Допускаются дефис и апостроф."
                return@setOnClickListener
            }
            val next = Entry(word, ru, "manual", 20)
            Store.add(next, old) {
                if (!isDestroyed && !isFinishing) {
                    if (!Store.entries.contains(next)) notice("Не удалось сохранить слово.")
                    refresh()
                }
            }
            panel.dismiss()
        }
    }
    panel.show()
}

internal fun Home.dictionary() {
    toggle("learn", "Запоминать подтверждённые слова", false)
    hint("После двух одинаковых исправлений похожего слова Клавдия применит замену при вводе и диктовке. Подтверждайте правку пробелом или знаком препинания. Слова и замены остаются на устройстве.")
    toggle("learnPhrases", "Запоминать сочетания слов", false)
    hint("При включённом обучении сохраняет по два или три введённых слова для подсказок и свайпа. Обучение можно отключить для отдельных приложений. Ручные записи доступны независимо от обучения.")
    val search = input("Поиск в словаре")
    val results = column()
    var limit = 24
    fun refresh() {
        results.removeAllViews()
        val find = search.text.toString().trim()
        val list = Store.entries.filter { it.word.contains(find, ignoreCase = true) ||
            it.scope.startsWith("swap:") && it.scope.substringAfterLast(':').contains(find, ignoreCase = true) }
        if (list.isEmpty()) {
            results.addView(label(if (find.isEmpty()) "Пока нет записей." else "Такого слова нет.", 15, muted), params(14))
            return
        }
        results.addView(label("Записей — ${list.size}", 14, muted), params(10))
        for (e in list.take(limit)) {
            val tag = if (e.ru) "RU" else "EN"
            val pair = e.scope.startsWith("swap:")
            val phrase = e.scope.startsWith("phrase:")
            val title = if (pair) e.scope.substringAfterLast(':') + " → " + e.word else e.word
            val origin = when {
                e.scope == "manual" -> profileName(e.scope)
                pair || phrase -> {
                    val state = if (e.weight < 2) "1 из 2 подтверждений" else "подтверждено · ${e.weight}"
                    profileName(e.scope.substringAfter(':').substringBefore(':')) + " · " + state
                }
                else -> "Изучено · ${profileName(e.scope)} · вес ${e.weight}"
            }
            val item = column(14).apply {
                background = ripple(surface)
                addView(label(title, 18, ink, true))
                addView(label("$tag  ·  $origin", 14, muted), params(3))
                isFocusable = true
                setOnClickListener {
                    if (pair || phrase) {
                        confirm("Удалить «$title»?", "Клавдия перестанет учитывать эту запись.") {
                            Store.change({ if (!isDestroyed) refresh() }) { delete(e) }
                        }
                        return@setOnClickListener
                    }
                    val labels = arrayOf("Изменить", "Добавить в словарь Android", "Удалить из словаря Клавдии")
                    dialog().setTitle(e.word).setItems(labels) { _, which ->
                        when (which) {
                            0 -> editEntry(e, ::refresh)
                            1 -> sendToAndroid(e)
                            2 -> confirm("Удалить «${e.word}»?", "Системная запись Android останется без изменений.") {
                                Store.change({ if (!isDestroyed) refresh() }) { delete(e) }
                            }
                        }
                    }.setNegativeButton("Закрыть", null).show()
                }
            }
            results.addView(item, params(6))
        }
        if (limit < list.size) results.addView(action("Показать ещё") {
            limit += 24
            refresh()
        }, params(10))
    }
    search.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) { limit = 24; refresh() }
    })
    body.addView(action("Добавить слово", true) { editEntry(null) { search.text.clear(); refresh() } }, params(14))
    body.addView(search, params(14))
    hint("Нажмите на слово, чтобы изменить его, передать в Android или удалить.")
    body.addView(results, params())
    refresh()
    header("Управление записями")
    link("Системный словарь", "Открыть настройки Android") { androidDictionary() }
    for (ru in listOf(true, false)) {
        val lang = if (ru) "RU" else "EN"
        body.addView(action("Сбросить изученные слова $lang", danger = true) {
            confirm("Сбросить обучение $lang?", "Слова второго языка и ручные записи сохранятся.", "Сбросить") {
                Store.change({ if (!isDestroyed) refresh() }) { forget(ru) }
            }
        }, params(7))
    }
}

internal fun Home.privacy() {
    card {
        addView(label("Защита ввода", 18, ink, true))
        addView(label("В полях пароля клавиатура принимает только нажатия. Для любого другого поля включите «Приватно» на панели, прежде чем вводить чувствительные данные.", 15, muted), params(6))
        addView(label("Клавдия не ведёт журнал сообщений. Личные слова и настройки хранятся на устройстве.", 15, muted), params(8))
    }
    header("Профили приложений")
    hint("Выбирайте профиль с клавиатуры в нужном приложении. Нажмите привязку ниже, чтобы снять её.")
    val profiles = Store.profiles().toSortedMap()
    fun detach(k: String) {
        Store.set(k, null)
        Store.set("allow." + k.removePrefix("app."), null)
    }
    if (profiles.isEmpty()) hint("Пока нет привязок.")
    for ((key, value) in profiles) {
        val pkg = key.removePrefix("app.")
        val deny = !Store.bool("allow.$pkg") || value == "code" || value == "private"
        link(pkg, profileName(value) + if (deny) " · без обучения" else "") {
            confirm("Снять привязку?", "Для $pkg снова будут действовать общие настройки.", "Снять") {
                detach(key)
                show(Section.PRIVACY, true)
            }
        }
    }
    if (profiles.isNotEmpty()) body.addView(action("Удалить все привязки", danger = true) {
        confirm("Удалить все привязки?", "Слова и веса профилей сохранятся.") {
            profiles.keys.forEach(::detach)
            show(Section.PRIVACY, true)
        }
    }, params(10))
    header("Сброс данных")
    body.addView(action("Очистить личный словарь", danger = true) {
        confirm("Очистить словарь?", "Все изученные и добавленные вручную слова будут удалены из словаря Клавдии.") {
            Store.change({ if (!isDestroyed) notice(if (Store.entries.isEmpty()) "Личный словарь очищен." else "Очистить словарь не удалось.") }) { clear() }
        }
    }, params(8))
    body.addView(action("Сбросить Клавдию", danger = true) {
        if (files.status.value.busy) {
            notice("Дождитесь завершения работы с файлами.")
        } else confirm("Сбросить все данные Клавдии?",
            "Удалятся настройки, личный словарь, привязки и копии моделей в приложении. Системный словарь и исходные файлы не изменятся.",
            "Сбросить") {
            files.remove(Models.all) {
                Store.reset {
                    if (!isDestroyed && !isFinishing) {
                        notice(if (Store.entries.isEmpty() && Models.all.none { it.path.exists() })
                            "Данные Клавдии сброшены." else "Сброс выполнен не полностью.")
                        show(Section.MAIN)
                    }
                }
            }
        }
    }, params(8))
    hint("Отключить Клавдию и вернуть предыдущую клавиатуру можно в системных настройках ввода.")
    body.addView(action("Настройки способов ввода") { openSystem(Settings.ACTION_INPUT_METHOD_SETTINGS) }, params(12))
}
