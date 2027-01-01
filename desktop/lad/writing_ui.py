"""Windows editor for a single, explicitly selected and re-verified range."""
from threading import Thread

from PySide6.QtCore import Qt, Signal, QTimer
from PySide6.QtWidgets import (QApplication, QDialog, QFrame, QGridLayout, QLabel,
                               QPlainTextEdit, QPushButton, QVBoxLayout)

from .audio import Session
from .ui import Switch, label, row
from .writing import ACTIONS, STYLES, rewrite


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
        self.preview = QPlainTextEdit()
        self.preview.setReadOnly(True)
        self.preview.setFocusPolicy(Qt.NoFocus)
        self.preview.setFixedHeight(135)
        layout.addWidget(self.preview)
        self.message = label("", "hint")
        self.message.setWordWrap(True)
        self.message.setMinimumHeight(34)
        layout.addWidget(self.message)
        grid = QGridLayout()
        self.items = {}
        for i, (key, (name, _)) in enumerate(ACTIONS.items()):
            button = control(name, lambda _, k=key: self.run(k))
            grid.addWidget(button, i // 3, i % 3)
            self.items[key] = button
        layout.addLayout(grid)
        tail = row()
        self.back = control("Исходный текст", self.reset)
        self.apply_button = control("Применить", self.apply)
        self.apply_button.setObjectName("apply")
        tail.addWidget(self.back)
        tail.addWidget(self.apply_button)
        layout.addLayout(tail)
        self.setFixedWidth(410)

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
        self.output = ""
        self.title.setText("ИИ-редактор")
        self.preview.setPlainText(self.source)
        self.message.setText("Выберите действие или нажмите «Голосом» и продиктуйте правку.")
        self.busy(False)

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
        if not ctrl.valid_size(ctrl.model_path):
            self.message.setText("В главном окне нажмите «Выбрать Qwen…» и укажите файл модели.")
            return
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
        self.title.setText(ACTIONS[action][0] + " · Qwen")
        self.message.setText("Готовлю вариант на этом устройстве…")
        self.busy(True)
        self.sequence += 1
        job = self.sequence
        text = self.source if action == "summary" else ctrl.personal.apply(self.source)
        lease = self.lease = ctrl.models.editor(ctrl.model_path)

        def work():
            value = error = ""
            try:
                if not lease.warmup():
                    raise ValueError("Не удалось загрузить Qwen.")
                value = rewrite(text, action, instruction, lease.generate)
            except ValueError as exc:
                error = str(exc)
            except Exception:
                error = "Не удалось завершить правку."
            finally:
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
        note = "Проверьте имена, даты и числа перед заменой."
        if self.title.text().startswith("Итоги"):
            note = "Ключевые фразы из исходной записи. Проверьте, все ли решения учтены."
        self.message.setText(error or ("Изменений нет" if value == self.source else note))
        self.busy(False)

    def apply(self):
        if self.output and self.check():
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
        self.preview.clear()
        self.message.clear()
