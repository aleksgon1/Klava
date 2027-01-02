@file:Suppress("DEPRECATION", "SetTextI18n")

package ru.lad.ime

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.window.OnBackInvokedDispatcher
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** The activities never retain fields across process death, record text or change the selected IME. */
open class HomeBase : Activity() {
    internal val dark by lazy {
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    internal val ink get() = if (dark) 0xFFF0F8F8.toInt() else 0xFF142E33.toInt()
    internal val muted get() = if (dark) 0xFFB8CBCB.toInt() else 0xFF4A6469.toInt()
    internal val surface get() = if (dark) 0xFF233539.toInt() else 0xFFFFFFFF.toInt()
    internal val canvasColor get() = if (dark) 0xFF132225.toInt() else 0xFFF1F6F5.toInt()
    internal val accent get() = if (dark) 0xFF80DFD6.toInt() else 0xFF006D66.toInt()
    internal val onAccent get() = if (dark) 0xFF002F2A.toInt() else 0xFFFFFFFF.toInt()
    internal val tint get() = if (dark) 0xFF244B49.toInt() else 0xFFDCF2EE.toInt()
    internal val warning get() = if (dark) 0xFFFFADA2.toInt() else 0xFFAF3223.toInt()
    internal val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal lateinit var body: LinearLayout
    internal lateinit var scroll: ScrollView

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    internal fun params(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = dp(top)
    }
    internal fun shape(color: Int, radius: Int = 14) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }
    internal fun ripple(color: Int) = RippleDrawable(ColorStateList.valueOf(0x226B9996), shape(color), null)
    internal fun column(padding: Int = 0) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(padding)
        setPadding(p, p, p, p)
    }
    internal fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    internal fun label(value: String, size: Int = 15, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(dp(1).toFloat(), 1f)
    }
    internal fun action(value: String, primary: Boolean = false, danger: Boolean = false,
                        click: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(47)
        minimumHeight = dp(47)
        stateListAnimator = null
        background = ripple(if (primary) accent else if (danger) canvasColor else tint)
        setTextColor(if (danger) warning else if (primary) onAccent else accent)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { click() }
    }
    internal fun card(block: LinearLayout.() -> Unit) = column(16).apply {
        background = shape(surface, 20)
        block()
        body.addView(this, params(12))
    }
    internal fun header(value: String) {
        body.addView(label(value, 18, ink, true).apply { isAccessibilityHeading = true }, params(22))
    }
    internal fun hint(value: String) { body.addView(label(value, 14, muted), params(8)) }
    internal fun input(hintText: String, multi: Boolean = false) = EditText(this).apply {
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        inputType = InputType.TYPE_CLASS_TEXT or if (multi)
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            (if (multi) EditorInfo.IME_ACTION_NONE else EditorInfo.IME_ACTION_DONE)
        minLines = if (multi) 2 else 1
        maxLines = if (multi) 5 else 1
        gravity = Gravity.TOP or Gravity.START
        hint = hintText
        setHintTextColor(muted)
        setTextColor(ink)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        textSize = 17f
        background = shape(canvasColor)
        minimumHeight = dp(48)
    }
    internal fun dialog() = AlertDialog.Builder(this,
        if (dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert)
    internal fun confirm(title: String, message: String, positive: String = "Удалить", yes: () -> Unit) {
        dialog().setTitle(title).setMessage(message).setNegativeButton("Отмена", null)
            .setPositiveButton(positive) { _, _ -> yes() }.show()
    }
    internal fun notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    internal fun openSystem(action: String) {
        runCatching { startActivity(Intent(action)) }.onFailure { notice("На этом устройстве нет такого раздела настроек.") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        val appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        val root = FrameLayout(this).apply {
            setBackgroundColor(canvasColor)
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        body = column(16).apply { isFocusableInTouchMode = true }
        scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = minOf(dp(680), MeasureSpec.getSize(widthMeasureSpec))
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            isSaveEnabled = false
            addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        root.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
        setContentView(root)
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else appearance, appearance)
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }
}

internal enum class Section(val title: String) {
    MAIN("Клавдия"), SETUP("Подключение"), INPUT("Настройки ввода"), LAYOUT("Раскладка"),
    GESTURES("Жесты"), MODELS("Модели"), SPEECH("Диктовка"), DICTIONARY("Мой словарь"),
    PRIVACY("Приватность")
}

class Home : HomeBase() {
    internal var section = Section.MAIN
    internal val files by lazy { lastNonConfigurationInstance as? HomeFiles ?: HomeFiles(applicationContext) }
    private var loaded = false
    private var lastStatus: Pair<Boolean, Boolean>? = null
    private var trial: EditText? = null
    private val keyboard get() = requireNotNull(getSystemService(InputMethodManager::class.java))
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { refreshSetup() }
    }

    internal fun enabled() = runCatching { keyboard.enabledInputMethodList.any { it.packageName == packageName } }
        .getOrDefault(false)
    private fun selected() = runCatching {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/') == packageName
    }.getOrDefault(false)
    private fun refreshSetup() {
        if (loaded && (section == Section.MAIN || section == Section.SETUP)
            && lastStatus != (enabled() to selected())) show(section)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        val initial = Section.entries.firstOrNull { it.name == savedInstanceState?.getString("section") }
            ?: Section.MAIN
        uiScope.launch {
            Store.ready.await()
            loaded = true
            show(initial)
            files.status.collect {
                if (section == Section.MODELS) show(section, keepScroll = true)
            }
        }
    }

    override fun onRetainNonConfigurationInstance(): Any = files
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("section", section.name)
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        refreshSetup()
        if (loaded && section == Section.SPEECH) show(section, keepScroll = true)
        runCatching { contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, observer) }
    }
    override fun onPause() {
        contentResolver.unregisterContentObserver(observer)
        super.onPause()
    }
    override fun onStop() {
        trial?.text?.clear()
        super.onStop()
    }
    override fun onDestroy() {
        if (!isChangingConfigurations) files.close()
        super.onDestroy()
    }
    // Only the Android 12/12L fallback. Android 13+ registers the platform
    // OnBackInvokedDispatcher callback above, including predictive back.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy callback on API 31–32")
    override fun onBackPressed() = back()
    private fun back() {
        if (section == Section.MAIN) finish() else show(Section.MAIN)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 71 && resultCode == RESULT_OK && data != null) importSelection(data)
        if (requestCode == OPEN_WORDS || requestCode == SAVE_WORDS)
            wordFileResult(requestCode, if (resultCode == RESULT_OK) data?.data else null)
    }

    internal fun show(target: Section, keepScroll: Boolean = false) {
        if (isFinishing || isDestroyed) return
        val y = if (keepScroll) scroll.scrollY else 0
        val previous = section
        if (target != previous) window.insetsController?.hide(WindowInsets.Type.ime())
        section = target
        body.removeAllViews()
        trial = null
        val top = row()
        if (section == Section.MAIN) {
            top.addView(ImageView(this).apply { setImageResource(R.drawable.ic_lad) }, dp(55), dp(55))
        } else {
            top.addView(action("←") { back() }.apply { textSize = 23f; contentDescription = "Назад" },
                dp(48), dp(48))
        }
        top.addView(column().apply {
            setPadding(dp(12), 0, 0, 0)
            addView(label(target.title, 26, ink, true).apply { isAccessibilityHeading = true })
            if (section == Section.MAIN) addView(label("Клавиатура RU и EN", 14, muted))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        body.addView(top, params(2))
        when (target) {
            Section.MAIN, Section.SETUP -> setup()
            Section.INPUT -> inputSettings()
            Section.LAYOUT -> layoutSettings()
            Section.GESTURES -> gestures()
            Section.SPEECH -> speechSettings()
            Section.MODELS -> models()
            Section.DICTIONARY -> dictionary()
            Section.PRIVACY -> privacy()
        }
        scroll.post { if (section == target) scroll.scrollTo(0, y) }
    }

    internal fun link(title: String, description: String, click: () -> Unit) {
        val line = row().apply {
            background = ripple(surface)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            addView(column().apply {
                addView(label(title, 17, ink, true))
                if (description.isNotBlank()) addView(label(description, 14, muted), params(2))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(label("›", 26, accent).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            isFocusable = true
            setOnClickListener { click() }
        }
        body.addView(line, params(8))
    }

    private fun setup() {
        val active = selected()
        val connected = active || enabled()
        lastStatus = connected to active
        val tested = Store.bool("tested", false)
        if (section == Section.SETUP || !active || !tested) {
            card {
                addView(label("Подключение", 19, ink, true))
                fun step(n: Int, done: Boolean, text: String) {
                    val row = row()
                    row.addView(label(if (done) "✓" else n.toString(), 15, if (done) onAccent else accent, true)
                        .apply { background = shape(if (done) accent else tint, 16); gravity = Gravity.CENTER },
                        dp(30), dp(30))
                    row.addView(label(text).apply { setPadding(dp(10), 0, 0, 0) })
                    addView(row, params(12))
                }
                step(1, connected, if (connected) "Клавиатура включена" else "Включите Клавдию в настройках Android")
                step(2, active, if (active) "Клавдия выбрана для ввода" else "Выберите Клавдию для ввода")
                step(3, tested, if (tested) "Пробный ввод выполнен" else "Проверьте обе раскладки")
                if (!connected || section == Section.SETUP) addView(action("Настройки способов ввода", !connected) {
                    openSystem(Settings.ACTION_INPUT_METHOD_SETTINGS)
                }, params(14))
                if (connected) addView(action(if (active) "Сменить клавиатуру" else "Выбрать клавиатуру", !active) {
                    keyboard.showInputMethodPicker()
                }, params(10))
                if (active) {
                    addView(label("Коснитесь поля. Проведите по пробелу в сторону для смены языка.", 14, muted), params(12))
                    val field = input("Привет! Hello!", true)
                    trial = field
                    addView(field, params(10))
                    addView(action(if (tested) "Очистить" else "Завершить проверку", !tested) {
                        if (!tested && field.text.isBlank()) {
                            field.error = "Введите пробный текст"
                        } else {
                            Store.set("tested", true)
                            field.text.clear()
                            window.insetsController?.hide(WindowInsets.Type.ime())
                            show(Section.MAIN)
                        }
                    }, params(10))
                }
            }
        }
        if (section == Section.SETUP) {
            hint("Вернуться к прежней клавиатуре можно через системный выбор способа ввода.")
            return
        }
        if (active && tested) link("Клавдия подключена", "Пробное поле и выбор клавиатуры") { show(Section.SETUP) }
        val voice = Store.bool("streaming") || Models.ready("whisper") || Models.ready("giga")
        val edit = Models.ready("qwen")
        link("Модели на устройстве",
            "Речь " + (if (voice) "готова" else "не установлена") + "  ·  " +
                if (edit) "Корректор готов" else "Корректор не установлен") { show(Section.MODELS) }
        header("Клавиатура")
        link("Настройки ввода", "Подсказки, автозамена и пробелы") { show(Section.INPUT) }
        link("Раскладка", "Экраны, высота клавиш и ряд цифр") { show(Section.LAYOUT) }
        link("Жесты", "Свайп, курсор и дополнительные символы") { show(Section.GESTURES) }
        link("Диктовка", "GigaAM v4, потоковый ввод и пунктуация") { show(Section.SPEECH) }
        link("Проверить редактор", "Сравнить исходник и предложенные правки") {
            startActivity(Intent().setClassName(this, "ru.lad.ime.Trainer"))
        }
        header("Личные данные")
        link("Мой словарь", "Слова, обучение и перенос между устройствами") { show(Section.DICTIONARY) }
        link("Приватность", "Профили приложений и сброс данных") { show(Section.PRIVACY) }
        if (!active || !tested) link("Подключение", "Настройки Android и пробное поле") { show(Section.SETUP) }
        hint("Клавдия работает без доступа к сети. Ввод с клавиш, свайп и эмодзи доступны без загрузки моделей.")
    }
}

class MicPermission : HomeBase() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        header("Микрофон для диктовки")
        card {
            addView(label("Клавдия распознаёт речь на этом устройстве. Записи не сохраняются."))
            addView(label("После выдачи разрешения вернитесь в нужное поле и нажмите микрофон ещё раз.",
                15, muted), params(8))
        }
        body.addView(action("Вернуться без записи") { finish() }, params(14))
        if (savedInstanceState == null) body.post {
            if (!isFinishing && !isDestroyed) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                    complete(true)
                else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 72)
            }
        }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 72) complete(results.firstOrNull() == PackageManager.PERMISSION_GRANTED)
    }
    private fun complete(granted: Boolean) {
        notice(if (granted) "Вернитесь в поле ввода и нажмите микрофон ещё раз."
            else "Диктовка отключена. Печать и редактор по-прежнему доступны.")
        finish()
    }
}
