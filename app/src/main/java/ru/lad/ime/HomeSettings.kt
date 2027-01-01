@file:Suppress("DEPRECATION", "SetTextI18n")

package ru.lad.ime

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*

internal fun Home.toggle(key: String, title: String, default: Boolean = true) {
    val enabledColors = intArrayOf(android.R.attr.state_checked)
    val states = arrayOf(enabledColors, intArrayOf())
    val control = Switch(this).apply {
        text = title
        setTextColor(ink)
        textSize = 16f
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(56)
        setPadding(dp(15), dp(10), dp(15), dp(10))
        switchPadding = dp(12)
        thumbTintList = ColorStateList(states, intArrayOf(accent, muted))
        trackTintList = ColorStateList(states, intArrayOf(tint, canvasColor))
        background = ripple(surface)
        isChecked = Store.bool(key, default)
        setOnCheckedChangeListener { _, checked -> Store.set(key, checked) }
    }
    body.addView(control, params(7))
}

internal fun Home.pick(key: String, title: String, default: String, vararg values: Pair<String, String>) {
    val current = Store.string(key, default)
    val index = values.indexOfFirst { it.first == current }
    link(title, values.getOrNull(index)?.second ?: current) {
        dialog().setTitle(title).setSingleChoiceItems(values.map { it.second }.toTypedArray(), index) { d, i ->
            Store.set(key, values[i].first)
            d.dismiss()
            show(section, true)
        }.setNegativeButton("Отмена", null).show()
    }
}

private fun Home.slider(key: String, title: String, default: Int, range: IntRange,
                        step: Int = 1, units: String = "dp") {
    card {
        val current = Store.num(key, default).coerceIn(range.first, range.last)
        val row = row()
        row.addView(label(title, 16, ink, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val value = label("$current $units", 15, accent, true)
        row.addView(value)
        addView(row)
        val slider = SeekBar(this@slider).apply {
            max = (range.last - range.first) / step
            progress = (current - range.first) / step
            minimumHeight = dp(45)
            contentDescription = title
            stateDescription = value.text
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var dragging = false
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    val n = range.first + progress * step
                    value.text = "$n $units"
                    bar.stateDescription = value.text
                    if (fromUser && !dragging) Store.set(key, n)
                }
                override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(bar: SeekBar) {
                    Store.set(key, range.first + bar.progress * step)
                    dragging = false
                }
            })
        }
        addView(slider, params(5))
    }
}

internal fun Home.inputSettings() {
    header("Текст")
    toggle("cap", "Заглавная буква в начале предложения")
    toggle("spaces", "Пробел после подсказки или свайпа")
    toggle("double", "Точка по двойному пробелу")
    hint("Второе касание пробела в течение 400 мс завершает предложение.")
    header("Подсказки")
    toggle("suggest", "Подсказки и следующее слово")
    hint("Клавдия учитывает предыдущие слова. Коснитесь продолжения, чтобы вставить его в текст.")
    toggle("phrases", "Предлагать продолжение фразы")
    hint("Коснитесь серой подсказки или проведите по ней вправо, чтобы вставить сразу несколько слов.")
    toggle("correct", "Автозамена опечаток")
    toggle("emoji", "Подсказки эмодзи")
    toggle("dynamic", "Уточнять касания у края клавиши")
    hint("В центре кнопки всегда вводится её буква. Отменить автозамену можно одним нажатием удаления.")
    toggle("adapt", "Учитывать частые промахи")
    hint("При включённом обучении Клавдия замечает, какую соседнюю букву вы выбираете после удаления. После трёх повторов граница касания немного смещается. Сохраняются только счётчики.")
    body.addView(action("Сбросить настройку касаний") {
        Store.set("tapCounts", null)
        notice("Границы клавиш восстановлены.")
    }, params(7))
    header("Отклик")
    toggle("haptic", "Тактильная отдача")
    hint("Вибрация зависит также от системных настроек.")
}

internal fun Home.layoutSettings() {
    header("Окно клавиатуры")
    val normal = "normal" to "Обычная"
    val left = "left" to "Левая рука"
    val right = "right" to "Правая рука"
    pick("narrow", "Узкое окно", "normal", normal, left, right)
    pick("wide", "Широкое окно", "split", "split" to "Две половины", normal, left, right)
    hint("При ширине от 600 dp действует настройка широкого окна. В разделённом режиме буквы у разрыва и пробел есть на обеих половинах.")
    slider("gap", "Зазор между половинами", 72, 0..180, 4)
    slider("rowP", "Высота ряда по вертикали", 50, 34..72)
    slider("rowL", "Высота ряда по горизонтали", 38, 30..58)
    slider("navRoom", "Место под системные кнопки", NavigationRoom.DEFAULT_DP, 0..NavigationRoom.MAX_DP, 4)
    hint("Если стрелка или системный глобус перекрывают клавиши, увеличьте отступ. При 0 dp Клавдия использует только размеры, которые сообщает Android.")
    header("Клавиши")
    toggle("digits", "Ряд цифр")
    toggle("hints", "Символы на буквах")
    toggle("compact", "Скрыть отдельные Ё и Ъ", false)
    hint("В полной раскладке Ё находится слева от 1. На английской клавиатуре на этом месте обратная кавычка. Удерживайте Е для Ё и Ь для Ъ.")
    pick("globe", "Клавиша смены языка", "left",
        "left" to "Слева", "right" to "Справа", "hidden" to "Скрыть")
}

internal fun Home.gestures() {
    toggle("swipe", "Свайп с нейросетью")
    hint("Проведите по буквам и отпустите палец. В верхней строке можно заменить слово, в нижней — выбрать следующее. Распознавание работает на устройстве.")
    toggle("swipeFlow", "Несколько слов одним свайпом")
    hint("Ведите палец через середину пробела между словами. Ненадолго задерживайтесь на первой и последней букве каждого слова. Отпустите палец, чтобы вставить всю фразу.")
    toggle("trail", "Показывать след пальца")
    val colors = listOf(0xFF00887D.toInt() to "Бирюзовый", 0xFF438BFE.toInt() to "Синий",
        0xFF9259DE.toInt() to "Фиолетовый", 0xFFE2643E.toInt() to "Оранжевый",
        0xFFE04787.toInt() to "Розовый")
    card {
        addView(label("Цвет следа", 16, ink, true))
        val choices = row()
        val selected = Store.num("trailColor", colors.first().first)
        for ((color, name) in colors) {
            val swatch = label(if (selected == color) "✓" else "", 20, 0xFFFFFFFF.toInt(), true).apply {
                gravity = Gravity.CENTER
                contentDescription = name
                isSelected = selected == color
                isFocusable = true
                background = ripple(color)
                setOnClickListener {
                    Store.set("trailColor", color)
                    show(section, true)
                }
            }
            choices.addView(swatch, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                marginStart = dp(3); marginEnd = dp(3)
            })
        }
        addView(choices, params(12))
    }
    slider("hold", "Удержание", 350, 200..800, 25, "мс")
    slider("langDp", "Сдвиг для смены языка", 32, 16..72, 2)
    header("Схема жестов")
    val examples = listOf(
        "а → б" to "Проведите по буквам и отпустите палец в конце слова.",
        "← RU →" to "Проведите по пробелу в любую сторону для смены языка.",
        "↑  ↔" to "Удержите центр пробела, проведите вверх, затем двигайте курсор в стороны или по строкам.",
        "RU   •" to "Удерживайте правый край пробела с микрофоном. Диктовка начнётся после отпускания.",
        "←  ⌫" to "Проведите от удаления влево, чтобы выделить слова. Верните палец вправо для отмены.",
        "◎  /  ," to "Удерживайте глобус для меню. Если он скрыт, удерживайте запятую.",
        "Е → Ё" to "Удерживайте клавишу и ведите к дополнительному символу. Для отмены выйдите за границы меню.",
        "⇧  ⇧" to "Дважды нажмите Shift для фиксации заглавных букв.")
    card {
        for ((glyph, text) in examples) {
            val line = row()
            line.addView(label(glyph, 15, accent, true).apply {
                gravity = Gravity.CENTER
                background = shape(tint, 11)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, dp(70), dp(44))
            line.addView(label(text, 14).apply { setPadding(dp(12), 0, 0, 0) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(line, params(if (childCount > 0) 16 else 0))
        }
    }
}

internal fun Home.speechSettings() {
    val allowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    card {
        addView(label(if (allowed) "Микрофон доступен" else "Микрофон выключен", 17, ink, true))
        addView(label("Запись начинается по нажатию на микрофон. Пока идёт диктовка, экран остаётся включённым даже во время пауз. Блокировка телефона останавливает запись. Аудио не записывается в файлы.",
            14, muted), params(6))
        if (!allowed) addView(action("Разрешить микрофон", true) {
            startActivity(Intent(this@speechSettings, MicPermission::class.java))
        }, params(12))
        addView(action("Разрешения приложения") {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null))) }.onFailure { notice("Настройки недоступны.") }
        }, params(8))
    }
    link("Установить и проверить модели", "Локальные файлы для речи и правок") { show(Section.MODELS) }
    header("Распознавание")
    fun state(id: String) = if (Models.ready(id)) "" else " · нет файлов"
    toggle("streaming", "Потоковая диктовка")
    hint("Встроенная GigaAM v4 показывает слова по ходу речи на русском и английском. До паузы текст может уточняться. Если выключить потоковый режим, Клавдия будет распознавать целые фразы после паузы.")
    pick("voiceDelivery", "Куда выводить диктовку", "auto", "auto" to "Автоматически",
        "panel" to "Вставлять по кнопке «Готово»", "inline" to "Сразу в поле ввода")
    hint("В режиме «Автоматически» в Заметках HONOR черновик виден на клавиатуре. Нажмите «Готово», чтобы вставить его целиком. В остальных приложениях слова появляются в поле ввода, если редактор это поддерживает.")
    pick("voice", "Модель для целых фраз", "", "" to "Выбрать из установленных",
        "giga" to "GigaAM v4 CTC" + state("giga"), "whisper" to "Whisper small" + state("whisper"))
    pick("language", "Язык Whisper", "auto", "auto" to "Определить автоматически",
        "ru" to "Русский", "en" to "English")
    hint("Whisper не требуется. Если потоковое распознавание прервётся, Клавдия попробует завершить фразу выбранной моделью. При автоматическом выборе используется установленная GigaAM v4 CTC, затем Whisper.")
    pick("punctuation", "Знаки препинания", "auto", "auto" to "Авто", "manual" to "Вручную",
        "literal" to "Буквально")
    pick("voiceStyle", "Стиль диктовки", "normal", "normal" to "Разговорный", "business" to "Деловой",
        "short" to "Краткий", "literal" to "Дословный", "summary" to "Итоги")
    hint("В режиме «Авто» деловой, краткий стиль и итоги предлагают вариант от Qwen после диктовки. Проверьте его перед заменой. Дословный режим отключает команды и очистку.")
    toggle("voiceTerms", "Приводить названия к привычному виду")
    hint("Например, «гит хаб» станет GitHub.")
    toggle("voiceLists", "Оформлять перечисления списком", false)
    toggle("voiceParagraphs", "Разбивать длинную речь на абзацы", false)
    toggle("voiceCommands", "Выполнять голосовые команды", false)
    hint("Произносите команду отдельно, с паузами. «Замени вторник на среду», «Удали последнее предложение», «Начни новый абзац». Команды действуют только на эту диктовку. Для правки выделения откройте «Редактор» → «Голосом».")
    toggle("removeFillers", "Убирать слова-паразиты")
    hint("В режиме «Авто» после паузы Клавдия убирает запинки и вводные слова в русской речи. Например, «Ну, я, э-э, хотел спросить» станет «Я хотел спросить». Чтобы сохранить речь дословно, выключите эту опцию.")
    toggle("neuralCleanup", "Сокращать речь с Qwen")
    toggle("fixRepairs", "Исправлять оговорки")
    hint("При сокращении с Qwen фраза «Во вторник, ой, в среду» станет «В среду». После «Готово» можно вернуть каждое значение отдельно.")
    hint("В режиме «Авто» с удалением слов-паразитов Qwen проверяет готовые предложения и последнюю фразу после «Готово». Добавьте Qwen3-1.7B-Q4_K_M.gguf в разделе моделей. Без него доступна обычная очистка.")
    hint("Распознавание загружается при показе клавиатуры, Qwen — с первым символом или запуском диктовки. Микрофон включается только по нажатию. Скрытие клавиатуры освобождает обе модели.")
    toggle("post", "Предлагать правку после диктовки", false)
    card {
        addView(label("Как надиктовать знаки", 17, ink, true))
        addView(label("В режиме «Авто» знаки расставляет модель. В режиме «Вручную» произнесите «план двоеточие новая строка купить хлеб».",
            15, muted), params(8))
        addView(label("План:\nКупить хлеб", 17, accent, true).apply {
            background = shape(tint)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }, params(12))
        addView(label("В режиме «Буквально» названия знаков остаются словами. Команды работают, если модель вернула их словами.",
            15, muted), params(10))
    }
}
