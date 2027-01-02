"""Windows editor for a single, explicitly selected and re-verified range."""
from threading import Thread

from PySide6.QtCore import Qt, Signal, QTimer
from PySide6.QtGui import QColor, QTextCursor
from PySide6.QtWidgets import (QApplication, QDialog, QFrame, QGridLayout, QLabel,
                               QPlainTextEdit, QPushButton, QTextEdit, QVBoxLayout)

from .audio import Session
from .edit_inspection import EditInspection
from .ui import Switch, label, row
from .writing import ACTIONS, STYLES, rewrite, summary_sources


def control(text, callback):
    button = QPushButton(text)
    button.setCursor(Qt.PointingHandCursor)
    button.setFocusPolicy(Qt.NoFocus)
    button.clicked.connect(callback)
    return button


class Preferences(QDialog):
    def __init__(self, controller):
        super().__init__(controller.window)
        self.setObjectName("home")
        self.setWindowTitle("Клавдия · Стиль и команды")
        self.setMinimumWidth(432)
        self.setAttribute(Qt.WA_DeleteOnClose)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(20, 18, 20, 18)
        layout.setSpacing(12)
        layout.addWidget(label("Стиль диктовки", "name"))
        settings = controller.settings
        current = settings.value("voice_style", "normal", str)
        group = QGridLayout()
        self.styles = {}
        for i, (key, title) in enumerate(STYLES.items()):
            def choose(_, mode=key):
                settings.setValue("voice_style", mode)
                for item, button in self.styles.items():
                    button.setChecked(mode == item)
                controller.show_style()
            button = control(title, choose)
            button.setCheckable(True)
            button.setChecked(key == current)
            button.setStyleSheet("QPushButton { background:#233147 } "
                                 "QPushButton:checked { background:#61ebc6; color:#10231f }")
            self.styles[key] = button
            group.addWidget(button, i // 3, i % 3)
        layout.addLayout(group)

        def hint(text):
            item = label(text, "hint")
            item.setWordWrap(True)
            layout.addWidget(item)
        hint("Деловой, краткий стиль и итоги предлагают вариант от Qwen после записи. "
             "Дословный режим отключает очистку, команды и словарь.")
        for key, value, default in (
                ("terms", "Названия и термины · GitHub, Wi-Fi", True),
                ("lists", "Оформлять перечисления списком", False),
                ("paragraphs", "Разбивать речь на абзацы", False),
                ("commands", "Выполнять голосовые команды", False)):
            part = row()
            toggle = Switch(value)
            toggle.setChecked(settings.value("voice_" + key, default, bool))
            toggle.toggled.connect(lambda state, k=key: settings.setValue("voice_" + k, state))
            part.addWidget(label(value), 1)
            part.addWidget(toggle)
            layout.addLayout(part)
        hint("Произнесите отдельной фразой «Удали последнее предложение», «Замени вторник на среду» "
             "или «Начни новый абзац». Команды меняют только текущую диктовку.")
        hint("Чтобы изменить выделение в другом приложении, нажмите Ctrl + Alt + E. "
             "Выберите действие или скажите, как изменить текст.")
        done = control("Готово", self.accept)
        done.setObjectName("action")
        done.setMinimumHeight(40)
        layout.addWidget(done)


class Preview(QPlainTextEdit):
    """Plain text only. No user text is ever interpreted as a link or markup."""
    activated = Signal(int)

    def __init__(self):
        super().__init__()
        self.setReadOnly(True)
        self.setFocusPolicy(Qt.NoFocus)
        self.links(False)
        self._marked = None
        self.textChanged.connect(self._invalidate_mark)

    def _invalidate_mark(self):
        self._marked = None

    def links(self, enabled):
        self.linked = enabled
        self.viewport().setCursor(Qt.PointingHandCursor if enabled else Qt.IBeamCursor)

    def mouseReleaseEvent(self, event):
        super().mouseReleaseEvent(event)
        if self.linked and event.button() == Qt.LeftButton and not self.textCursor().hasSelection():
            cursor = self.cursorForPosition(event.position().toPoint())
            if self.cursorRect(cursor).top() <= event.position().y() <= self.cursorRect(cursor).bottom():
                self.activated.emit(cursor.blockNumber())

    def mark(self, text, start, end, *, original=False):
        # Rebuilding a long Qt document also reflows every paragraph.
        if self._marked != text:
            self.setPlainText(text)
            self._marked = text

        def position(i):
            # Qt counts UTF-16 code units and normalizes CRLF to a single block separator.
            return len(text[:i].replace("\r\n", "\n").encode("utf-16-le", "surrogatepass")) // 2

        first = position(start)
        cursor = self.textCursor()
        cursor.setPosition(first)
        self.setTextCursor(cursor)
        self.centerCursor()
        if start == end:
            self.setExtraSelections([])
            return
        cursor.setPosition(position(end), QTextCursor.KeepAnchor)
        highlight = QTextEdit.ExtraSelection()
        highlight.cursor = cursor
        highlight.format.setBackground(QColor("#77374b" if original else "#155d53"))
        highlight.format.setForeground(QColor("#ffffff"))
        self.setExtraSelections([highlight])


class WritingPanel(QFrame):
    """A preview never takes focus away from the selected document."""
    completed = Signal(int, str, str)

    def __init__(self, owner):
        super().__init__(None, Qt.Tool | Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint |
                         Qt.WindowDoesNotAcceptFocus)
        self.owner = owner
        self.setAttribute(Qt.WA_ShowWithoutActivating)
        self.setObjectName("bubble")
        self.setWindowTitle("Редактор Клавдии")
        self.setStyleSheet("QPushButton { background:#273750; padding:7px 8px; }"
                           "QPushButton:hover { background:#364d68; }"
                           "QPushButton#apply:enabled { background:#61ebc6; color:#10231f; }"
                           "QPushButton:disabled { background:#1d2a3d; color:#788ca5; }"
                           "QPlainTextEdit { font-size:15px; background:#101620; border-radius:8px; padding:7px; }")
        self.sequence = 0
        self.lease = self.audio = self.valid = self.writer = None
        self.draining = None  # Keep the cancelled QThread alive until the device is closed.
        self.source = self.output = ""
        self.completed.connect(self.result)
        self.expiry = QTimer(self, interval=180000, singleShot=True)
        self.expiry.timeout.connect(self.dismiss)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(14, 12, 14, 12)
        bar = row()
        self.title = label("ИИ-редактор")
        bar.addWidget(self.title, 1)
        bar.addWidget(control("Закрыть", self.dismiss))
        layout.addLayout(bar)
        self.original = Preview()
        self.original.setFixedHeight(100)
        self.original.setAccessibleName("Исходный текст")
        layout.addWidget(self.original)
        self.preview = Preview()
        self.preview.activated.connect(self.show_source)
        self.preview.setAccessibleName("Предлагаемый вариант")
        self.preview.setFixedHeight(135)
        layout.addWidget(self.preview)
        self.message = label("", "hint")
        self.message.setWordWrap(True)
        self.message.setMinimumHeight(34)
        layout.addWidget(self.message)
        self.actions = QFrame()
        grid = QGridLayout(self.actions)
        grid.setContentsMargins(0, 0, 0, 0)
        self.items = {}
        for i, (key, (name, _)) in enumerate(ACTIONS.items()):
            button = control(name, lambda _, k=key: self.run(k))
            span = 3 if i == len(ACTIONS) - 1 and i % 3 == 0 else 1
            grid.addWidget(button, i // 3, i % 3, 1, span)
            self.items[key] = button
        layout.addWidget(self.actions)
        self.tools = QFrame()
        bar = row()
        self.tools.setLayout(bar)
        bar.setContentsMargins(0, 0, 0, 0)
        self.previous = control("‹", lambda: self.browse(-1))
        self.previous.setAccessibleName("Предыдущая правка")
        self.next = control("›", lambda: self.browse(1))
        self.next.setAccessibleName("Следующая правка")
        for arrow in (self.previous, self.next):
            arrow.setMinimumWidth(44)
        self.index = label("")
        self.restore = control("Вернуть фрагмент", self.toggle_change)
        for item in (self.previous, self.index, self.next, self.restore):
            bar.addWidget(item, int(item is self.restore))
        layout.addWidget(self.tools)
        tail = row()
        self.back = control("Исходный текст", self.go_back)
        self.apply_button = control("Применить", self.apply)
        self.apply_button.setObjectName("apply")
        tail.addWidget(self.back)
        tail.addWidget(self.apply_button)
        layout.addLayout(tail)
        self.setFixedWidth(410)
        self.clear_inspection()

    def present(self, text, anchor, valid, writer, action=None):
        self.dismiss()
        self.source, self.valid, self.writer = text, valid, writer
        self.reset()
        self.adjustSize()
        screen = (QApplication.screenAt(anchor) or QApplication.primaryScreen()).availableGeometry()
        x = min(anchor.x(), screen.right() - self.width())
        y = anchor.y() + 12
        if y + self.height() > screen.bottom():
            y = anchor.y() - self.height() - 20
        self.move(max(screen.left(), x), max(screen.top(), y))
        self.show()
        if action:
            self.run(action)

    def reset(self):
        self.clear_inspection()
        self.output = ""
        self.title.setText("ИИ-редактор")
        self.preview.setPlainText(self.source)
        self.message.setText("Выберите действие или нажмите «Голосом» и продиктуйте правку.")
        self.busy(False)

    def clear_inspection(self):
        self.action = ""
        self.inspection = None
        self.refs = []
        self.source_open = False
        self.position = 0
        self.original.setExtraSelections([])
        self.original.clear()
        self.original.hide()
        self.tools.hide()
        self.actions.show()
        self.preview.links(False)
        self.preview.setExtraSelections([])
        self.preview.setFixedHeight(135)
        self.back.setText("Исходный текст")

    def show_source(self, index):
        if not self.check():
            self.dismiss()
            return
        if not 0 <= index < len(self.refs):
            return
        self.source_open = True
        ref = self.refs[index]
        self.summary_scroll = self.preview.verticalScrollBar().value()
        self.title.setText(f"Пункт {index + 1} · Абзац {ref.paragraph}")
        self.preview.links(False)
        self.preview.mark(self.source, ref.start, ref.end)
        self.message.setText("Выделенная фраза вошла в итоги. Сверьте её с соседними предложениями.")
        self.back.setText("‹ К итогам")
        self.apply_button.setEnabled(False)
        self.expiry.start()

    def show_summary(self):
        self.source_open = False
        self.actions.hide()
        self.title.setText("Итоги")
        self.preview.setFixedHeight(260)
        self.preview.setExtraSelections([])
        self.preview.setPlainText(self.output)
        self.preview.links(True)
        self.message.setText("Нажмите на пункт, чтобы увидеть его в исходной записи.")
        self.back.setText("Исходный текст")
        self.busy(False)

    def go_back(self):
        if self.source_open:
            self.show_summary()
            self.preview.verticalScrollBar().setValue(self.summary_scroll)
        else:
            self.reset()

    def browse(self, step):
        if not self.check():
            self.dismiss()
            return
        if not self.inspection:
            return
        count = len(self.inspection.changes)
        self.position = (self.position + step) % count
        edit = self.inspection.changes[self.position]
        self.output, start, end = self.inspection.render(self.position)
        self.original.mark(self.source, edit.start, edit.end, original=True)
        self.preview.mark(self.output, start, end)
        restored = self.position in self.inspection.reverted
        self.restore.setText("Повторить правку" if restored else "Вернуть фрагмент")
        self.index.setText(f"{self.position + 1} / {count}")
        self.previous.setVisible(count > 1)
        self.next.setVisible(count > 1)
        self.message.setText("Сверху исходный текст, снизу итог. До применения текст в поле не меняется.")
        self.busy(False)

    def toggle_change(self):
        if self.inspection:
            self.inspection.toggle(self.position)
            self.browse(0)

    def busy(self, state):
        self.expiry.start()
        self.back.setEnabled(not state)
        self.apply_button.setEnabled(not state and bool(self.output) and self.output != self.source)
        for key, item in self.items.items():
            recording = key == "custom" and self.audio is not None
            item.setEnabled(not state or recording)
            item.setText("Готово" if recording else ACTIONS[key][0])

    def check(self):
        try:
            return self.valid is not None and self.valid()
        except Exception:
            return False

    def run(self, action, instruction=""):
        if not self.check():
            self.dismiss()
            return
        if self.audio:
            self.audio.stop()
            self.message.setText("Распознаю инструкцию…")
            return
        ctrl = self.owner
        if action != "layout" and not ctrl.valid_size(ctrl.model_path):
            self.message.setText("В главном окне нажмите «Выбрать Qwen…» и укажите файл модели.")
            return
        self.action = action
        if action == "custom" and not instruction:
            if self.draining is not None or ctrl.session is not None:
                self.message.setText("Микрофон освобождается. Повторите через секунду.")
                return
            self.audio = Session()
            ctrl.models.prepare_speech()
            self.audio.load_engine = ctrl.models.speech
            ctrl.models.prepare_editor(ctrl.model_path)
            self.audio.partial.connect(self.heard)
            self.audio.finished.connect(self.recorded)
            self.message.setText("Слушаю. Опишите правку, затем нажмите «Готово».")
            self.busy(True)
            self.audio.start()
            return
        self.title.setText(ACTIONS[action][0] + ("" if action == "layout" else " · Qwen"))
        self.message.setText("Готовлю вариант на этом устройстве…")
        self.busy(True)
        self.sequence += 1
        job = self.sequence
        text = self.source if action in ("summary", "layout") else ctrl.personal.apply(self.source)
        lease = self.lease = None if action == "layout" else ctrl.models.editor(ctrl.model_path)

        def work():
            value = error = ""
            try:
                if lease and not lease.warmup():
                    raise ValueError("Не удалось загрузить Qwen.")
                value = rewrite(text, action, instruction, lease.generate if lease else None)
            except ValueError as exc:
                error = str(exc)
            except Exception:
                error = "Не удалось завершить правку."
            finally:
                if lease:
                    lease.close()
            if job == self.sequence:
                self.completed.emit(job, value, error)
        Thread(target=work, daemon=True, name="Klavdia preview").start()

    def heard(self, text):
        if self.sender() is self.audio:
            self.message.setText(text[-85:])

    def recorded(self):
        audio = self.sender()
        if audio is None:
            return
        audio.deleteLater()
        if audio is self.draining:
            self.draining = None
            # A cancelled stream can enter load_engine just after dismiss cleared
            # the pool. Release that load without disturbing a new text preview.
            if self.lease is None:
                self.release()
            return
        if audio is not self.audio:
            return
        self.audio = None
        self.busy(False)
        if audio.text.strip() and not audio.error and not audio.cancelled:
            self.run("custom", audio.text.strip())
        else:
            self.message.setText(audio.error or "Речь не распознана. Попробуйте ещё раз.")
            self.release()

    def release(self):
        if not self.owner.session and not self.owner.window.keys.isChecked():
            self.owner.models.clear()

    def result(self, job, value, error):
        if job != self.sequence:
            return
        self.lease = None
        self.release()
        if not self.check():
            self.dismiss()
            return
        self.output = value
        self.preview.setPlainText(value or self.source)
        if value and value != self.source:
            if self.action == "summary":
                self.refs = summary_sources(self.source, value)
                if self.refs:
                    self.show_summary()
                    return
            else:
                self.inspection = EditInspection(self.source, value, layout=self.action == "layout")
                self.actions.hide()
                self.original.show()
                self.tools.show()
                self.browse(0)
                return
        note = "Проверьте имена, даты и числа перед заменой."
        if self.title.text().startswith("Итоги"):
            note = "Ключевые фразы из исходной записи. Проверьте, все ли решения учтены."
        self.message.setText(error or ("Изменений нет" if value == self.source else note))
        self.busy(False)

    def apply(self):
        if self.source_open:
            return
        if self.output and self.output != self.source and self.check():
            try:
                self.writer(self.output)
            except Exception:
                self.owner.notify("Выделение изменилось. Проверьте текст в поле.")
        self.dismiss()

    def dismiss(self):
        self.sequence += 1
        self.hide()
        self.expiry.stop()
        if self.audio is not None:
            self.draining, self.audio = self.audio, None
            self.draining.stop(True)
        if self.lease:
            self.lease.cancel()
            self.lease = None
        if self.valid:
            self.release()
        self.valid = self.writer = None
        self.source = self.output = ""
        self.clear_inspection()
        self.preview.clear()
        self.message.clear()
