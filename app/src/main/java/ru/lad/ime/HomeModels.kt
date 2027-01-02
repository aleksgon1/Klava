@file:Suppress("DEPRECATION")

package ru.lad.ime

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ProgressBar
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal data class HomeFileState(val busy: Boolean = false, val message: String = "",
                                  val checks: Map<String, Boolean> = emptyMap())

/** Foreground-only, user-initiated operations. Rotation reattaches to the same in-memory state. */
internal class HomeFiles(private val app: Context) {
    // Only the checked spellings, in memory during the Android save dialog.
    var pendingWords: List<String>? = null
    private val io = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())
    val status = MutableStateFlow(HomeFileState())
    private fun start(title: String, work: suspend () -> HomeFileState) {
        if (status.value.busy) return
        status.value = HomeFileState(true, title)
        io.launch {
            status.value = try { work() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { HomeFileState(message = "Операция не завершена. Проверьте доступ к файлу и свободное место.") }
        }
    }
    fun install(uris: List<Uri>) = start("Проверяем локальные файлы…") {
        val accepted = mutableListOf<Weight>()
        val rejected = mutableListOf<Int>()
        for ((index, uri) in uris.withIndex()) {
            currentCoroutineContext().ensureActive()
            status.value = HomeFileState(true, "Импорт и проверка SHA-256  ·  ${index + 1} из ${uris.size}")
            try {
                accepted.add(Models.install(app, uri))
            } catch (_: Exception) { rejected.add(index + 1) }
        }
        val text = buildString {
            if (accepted.isNotEmpty()) append("Установлено файлов — ${accepted.size}. Контрольные суммы совпали.")
            if (rejected.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append("Не приняты файлы под номерами ${rejected.joinToString()}. Проверьте версию, целостность и свободное место. Переустанавливать остальные файлы не нужно.")
            }
        }
        HomeFileState(message = text, checks = accepted.associate { it.id to true })
    }
    fun verify() = start("Проверяем SHA-256 установленных файлов…") {
        val results = Models.all.filter { it.path.isFile }.associate { weight ->
            currentCoroutineContext().ensureActive()
            weight.id to runCatching { Models.verify(weight) }.getOrDefault(false)
        }
        val text = when {
            results.isEmpty() -> "В приложении пока нет файлов моделей."
            results.values.all { it } -> "Контрольные суммы всех установленных файлов совпали."
            else -> "Есть повреждённый файл. Импортируйте его повторно из комплекта."
        }
        HomeFileState(message = text, checks = results)
    }
    fun remove(weights: List<Weight>, after: (() -> Unit)? = null) = start("Освобождаем место…") {
        val ok = synchronized(Models) {
            Engines.unload()
            weights.map { !it.path.exists() || it.path.delete() }.all { it }
        }
        if (after != null) withContext(Dispatchers.Main) { after() }
        HomeFileState(message = if (ok) "Удалено с устройства." else "Некоторые файлы удалить не удалось.")
    }
    fun close() = io.cancel()
}

internal fun Home.importSelection(data: Intent) {
    val uris = linkedSetOf<Uri>()
    data.data?.let { uris.add(it) }
    data.clipData?.let { clip ->
        for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
    }
    if (uris.isEmpty() || uris.any { it.scheme != "content" }) {
        notice("Выберите файлы через системное приложение «Файлы».")
        return
    }
    files.install(uris.toList())
}

internal fun Home.models() {
    val state = files.status.value
    fun size(bytes: Long) = Formatter.formatFileSize(this, bytes)
    val installed = Models.all.filter { it.installed }
    val missing = Models.all - installed.toSet()
    fun ready(id: String) = Models.ready(id) && state.checks[id] != false &&
        (id != "giga" || state.checks["tokens"] != false)
    card {
        addView(label("${size(installed.sumOf { it.size })} импортировано", 21, ink, true))
        val speech = listOf("whisper", "giga").filter(::ready)
            .joinToString { if (it == "whisper") "Whisper" else "GigaAM v4 CTC" }
        addView(label("Потоковая GigaAM v4 встроена. Можно сразу диктовать по-русски и по-английски.", 15, muted), params(7))
        if (speech.isNotEmpty()) addView(label("Для ввода по фразам также доступны $speech.", 15, muted), params(4))
        addView(label(if (ready("qwen")) "Qwen готов к сокращению диктовки и проверке фраз."
            else "Для сокращения диктовки и правки добавьте Qwen3-1.7B-Q4_K_M.gguf.", 15, muted), params(4))
        if (missing.isNotEmpty()) addView(label("До полного комплекта ещё ${size(missing.sumOf { it.size })}.", 14, muted), params(6))
        if (state.busy) addView(ProgressBar(this@models, null, android.R.attr.progressBarStyleHorizontal)
            .apply { isIndeterminate = true }, params(12))
        if (state.message.isNotBlank()) addView(label(state.message, 15, accent, true), params(12))
        if (!state.busy) {
            addView(action("Выбрать файлы моделей", true) {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "*/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                }
                runCatching { startActivityForResult(pick, 71) }
                    .onFailure { notice("Не удалось открыть выбор файлов Android.") }
            }, params(14))
            if (Models.all.any { it.path.isFile }) addView(action("Проверить целостность") {
                files.verify()
            }, params(9))
        }
    }
    hint("Дополнительные модели можно выбрать сразу или по одной. Файлы копируются в память приложения после проверки. Для GigaAM v4 CTC нужны модель и tokens.txt.")
    header("Файлы комплекта")
    for (w in Models.all) card {
        val line = row()
        line.addView(label(w.title, 16, ink, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        line.addView(label(size(w.size), 14, muted))
        addView(line)
        addView(label(w.file, 14, muted).apply { setTextIsSelectable(true) }, params(5))
        val fileStatus = when {
            state.checks[w.id] == false -> "Ошибка проверки"
            !w.installed -> "Нет файла"
            w.id == "giga" && !Models.ready("tokens") -> "Нужен tokens.txt"
            w.id == "tokens" && !Models.get("giga").installed -> "Нужна модель GigaAM"
            state.checks[w.id] == true -> "SHA-256 совпадает"
            else -> "Установлен"
        }
        addView(label("$fileStatus  ·  ${w.version}", 14, if (w.installed && state.checks[w.id] != false) accent else muted), params(6))
        if (!state.busy && w.path.isFile) addView(action("Удалить файл", danger = true) {
            confirm("Удалить ${w.title}?", "Удалится только копия приложения. Файл из комплекта можно будет импортировать снова.") {
                files.remove(listOf(w))
            }
        }, params(10))
    }
}
