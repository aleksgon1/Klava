"""Connect dictation to the local editor or one specific, verified external field."""
import sys
from dataclasses import dataclass
from pathlib import Path
from time import monotonic

from PySide6.QtCore import QObject, QPoint, QSettings, QTimer, Qt, QEvent
from PySide6.QtGui import QCursor, QKeyEvent, QKeySequence, QShortcut, QTextCursor
from PySide6.QtWidgets import QApplication, QFileDialog, QMenu, QSystemTrayIcon

from .assets import PREDICT
from .audio import Session
from .fillers import clean_dictation
from .keyboard import Keyboard
from .dictionary import DictionaryDialog, EditorLearning
from .personal import Personal
from .polish import Polish
from .qwen import MODEL_NAME, MODEL_SIZE, runtime_dir
from .review import RepairReview
from .spoken_tools import format_spoken
from .writing import STYLES
from .writing_ui import Preferences, WritingPanel
from .warm import WarmModels
from .targets import create_backend
from .ui import Bubble, COMBO, Window


def continuation(before, after):
    if not before or not after:
        return before or after
    gap = not (before[-1].isspace() or after[0].isspace() or before[-1] in "([«/-"
               or after[0] in ".,?!:;)/»")
    return before + (" " if gap else "") + after


@dataclass(repr=False)
class PausedVoice:
    text: str
    target: object
    live: object
    draft: object
    revision: int
    expires: float

    def matches(self):
        if monotonic() >= self.expires:
            return False
        if self.live:
            return self.live.text == self.text and self.live.can_resume()
        editor = self.draft.editor
        cursor = editor.textCursor()
        return (editor.document().revision() == self.revision and
                not cursor.hasSelection() and cursor.position() == self.draft.end)


class Draft:
    """Replace one live text range, keeping the surrounding document and one undo step."""
    def __init__(self, editor):
        self.editor = editor
        cursor = editor.textCursor()
        self.start, self.end = cursor.selectionStart(), cursor.selectionEnd()
        self.inserted = False
        self.prefix = ""
        if self.start and not cursor.hasSelection():
            char = editor.document().characterAt(self.start - 1)
            if not char.isspace() and char not in "([{«":
                self.prefix = " "

    def update(self, text):
        if not text:
            return
        c = self.editor.textCursor()
        c.setPosition(self.start)
        c.setPosition(self.end, QTextCursor.KeepAnchor)
        if self.inserted:
            c.joinPreviousEditBlock()
        else:
            c.beginEditBlock()
        c.insertText(self.prefix + text)
        self.end = c.position()
        c.endEditBlock()
        self.editor.setTextCursor(c)
        self.editor.ensureCursorVisible()
        self.inserted = True

    def cancel(self):
        if self.inserted:
            self.editor.undo()
            self.editor.document().clearUndoRedoStacks(
                self.editor.document().Stacks.RedoStack)


class Controller(QObject):
    def __init__(self, backend=None, settings=None, session_factory=Session, test=False):
        super().__init__()
        self.app = QApplication.instance()
        self.backend = backend or create_backend()
        # Keep the original settings namespace across the application rename.
        self.settings = settings or QSettings("Lad", "Dictation")
        self.personal = Personal(self.settings)
        self._virtual_input = False
        self.session_factory = session_factory
        self.window = w = Window()
        self.popup = Bubble(settings=self.settings)
        self.keyboard = self.engine = self.session = self.draft = None
        self.live = self.live_error = None
        self.paused = None
        self.pausing = self.resume_prompt = False
        self.prior = ""
        self.expiry = QTimer(self, singleShot=True, interval=300000)
        self.expiry.timeout.connect(self.forget_pause)
        self.stopping = False
        self.target = self.candidate = self.keys_target = None
        self.quitting = self.combo_down = False
        self.started = 0
        self.ticks = 0
        self.home_hint = (f"Для ввода в другом приложении нажмите {COMBO} в текстовом поле."
                          if self.backend.available else self.backend.reason)
        w.hint.setText(self.home_hint)
        if sys.platform == "win32" and self.backend.available:
            self.home_hint = f"Для диктовки прямо у курсора нажмите {COMBO} в нужном поле."
            w.hint.setText(self.home_hint)
            w.mic.setToolTip("Щёлкните в поле ввода. Микрофон можно перетащить мышью.")
        w.action.clicked.connect(self.toggle_local)
        w.pause.clicked.connect(self.pause)
        w.cancel.connect(self.cancel)
        w.closing.connect(self.exit)
        w.editor.clicked.connect(self.local_mic)
        w.mic.setChecked(self.settings.value("mic", False, bool))
        w.mic.toggled.connect(self.mic_mode)
        w.keys.toggled.connect(self.keyboard_mode)
        self.learning = EditorLearning(w.editor, self.personal,
                                       lambda: not self.session and not self._virtual_input)
        w.editor.cursorPositionChanged.connect(self.local_keys_changed, Qt.QueuedConnection)
        w.fillers.setChecked(self.settings.value("remove_fillers", True, bool))
        w.fillers.toggled.connect(lambda enabled: self.settings.setValue("remove_fillers", enabled))
        self.model_path = None
        self.writer = None
        self.style = "normal"
        self.edit_pressed = False
        self.review = None
        self.models = WarmModels() if sys.platform == "win32" else None
        if sys.platform == "win32":
            self.review = RepairReview()
            self.writer = WritingPanel(self)
            self.show_style()
            w.styles.clicked.connect(self.preferences)
            w.writing.clicked.connect(lambda: self.open_passage(True))
            w.dictionary.clicked.connect(self.open_dictionary)
            if not self.backend.available:
                self.edit_key = QShortcut(QKeySequence("Ctrl+Alt+E"), w,
                                          activated=lambda: self.open_passage(True))
            w.repairs.setChecked(self.settings.value("fix_repairs", True, bool))
            w.repairs.toggled.connect(self.repair_mode)
            folder = Path(sys.executable).parent if getattr(sys, "frozen", False) else Path(__file__).resolve().parents[1]
            configured = self.settings.value("qwen_model", "", str)
            self.model_path = Path(configured) if configured else folder / "models" / MODEL_NAME
            w.model_button.clicked.connect(self.choose_model)
            w.fillers.toggled.connect(self.refresh_model)
            self.refresh_model()
            w.neural.toggled.connect(self.neural_mode)
            w.editor.document().contentsChange.connect(lambda _pos, _removed, added: self.on_input(added))
        self.popup.mic.clicked.connect(self.bubble_clicked)
        self.popup.abort.clicked.connect(self.cancel)
        self.popup.pause.clicked.connect(self.pause)
        if not self.backend.available:
            self.key = QShortcut(QKeySequence("Ctrl+Alt+D"), w, activated=self.toggle_local)
        self.tray = None
        if not test and QSystemTrayIcon.isSystemTrayAvailable():
            self.tray = QSystemTrayIcon(w.windowIcon(), self)
            self.tray.setToolTip(w.windowTitle())
            self.tray.activated.connect(self.tray_click)
            self.menu = QMenu()
            self.menu.addAction("Открыть Клавдию", self.restore)
            self.menu.addAction("Начать или завершить диктовку", self.tray_dictate)
            self.menu.addSeparator()
            self.menu.addAction("Выйти", self.exit)
            self.tray.setContextMenu(self.menu)
            self.tray.show()
            w.tray_button.clicked.connect(w.hide)
        else:
            w.tray_button.hide()
        self.clock = QTimer(self, interval=30)
        self.clock.timeout.connect(self.poll)
        self.delay = QTimer(self, singleShot=True, interval=110)
        self.delay.timeout.connect(self.external_click)
        if not test:
            self.clock.start()
        self.app.aboutToQuit.connect(self.shutdown)

    @staticmethod
    def valid_size(path):
        try:
            return path.is_absolute() and not path.drive.startswith("\\\\") and path.stat().st_size == MODEL_SIZE
        except (OSError, ValueError):
            return False

    def refresh_model(self):
        w = self.window
        ready = runtime_dir() is not None and self.valid_size(self.model_path)
        enabled = ready and w.fillers.isChecked() and self.session is None
        w.neural.setEnabled(enabled)
        # A missing model or disabled parent option must not erase the preference.
        previous = w.neural.blockSignals(True)
        w.neural.setChecked(enabled and self.settings.value("neural_cleanup", True, bool))
        w.neural.blockSignals(previous)
        w.repairs.setEnabled(w.neural.isChecked() and self.session is None)
        if not w.neural.isChecked() and self.session is None:
            self.models.release_editor()
        w.model_button.setText("Сокращать с Qwen" if ready else "Выбрать Qwen…")
        w.model_button.setToolTip(f"Заменить модель · {self.model_path}" if ready
                                  else f"Выберите локальный файл {MODEL_NAME}")

    def repair_mode(self, enabled):
        self.settings.setValue("fix_repairs", enabled)
        if not enabled:
            self.review.dismiss()

    def neural_mode(self, enabled):
        self.window.repairs.setEnabled(enabled and self.session is None)
        self.settings.setValue("neural_cleanup", enabled)
        if not enabled:
            self.models.release_editor()

    def choose_model(self):
        if self.session:
            return
        w = self.window
        if not runtime_dir():
            w.hint.setText("В этой сборке нет локального движка Qwen.")
            return
        name, _ = QFileDialog.getOpenFileName(w, "Выберите локальную модель Qwen3", "",
                                              "Модель Qwen3 (*.gguf)")
        if not name:
            return
        path = Path(name)
        if not self.valid_size(path):
            w.hint.setText(f"Нужен локальный файл {MODEL_NAME} размером 1,1 ГБ.")
            return
        self.models.release_editor()
        self.model_path = path
        self.settings.setValue("qwen_model", str(path))
        self.settings.setValue("neural_cleanup", True)
        w.fillers.setChecked(True)
        self.refresh_model()
        w.hint.setText("Qwen выбран. Проверю файл при первом вводе или запуске диктовки.")

    def show_style(self):
        style = self.settings.value("voice_style", "normal", str)
        self.style = style if style in STYLES else "normal"
        self.window.styles.setText("Стиль и команды" if self.style == "normal" else STYLES[self.style] + "  ▾")

    def preferences(self):
        if self.session:
            return
        self.writer.dismiss()
        dialog = Preferences(self)
        dialog.exec()

    def open_passage(self, local=False):
        if self.session or not self.writer:
            return
        if self.writer.isVisible():
            self.writer.dismiss()
            return
        self.review.dismiss()
        self.hide_popup()
        self.delay.stop()
        editor = self.window.editor
        if local or self.window.isActiveWindow():
            cursor = editor.textCursor()
            doc = editor.document()
            revision = doc.revision()
            start, end = cursor.selectionStart(), cursor.selectionEnd()
            whole = not cursor.hasSelection()
            source = editor.toPlainText() if whole else cursor.selectedText().replace("\u2029", "\n")
            if not source.strip() or len(source) > 32000:
                self.notify("Выделите текст длиной до 32 000 символов.")
                return
            def valid():
                now = editor.textCursor()
                return (self.window.isVisible() and self.window.isActiveWindow() and
                        doc.revision() == revision and (start, end) == (now.selectionStart(), now.selectionEnd()))
            def write(value):
                if valid():
                    c = editor.textCursor()
                    if whole:
                        c.select(QTextCursor.Document)
                    self._virtual_input = True
                    try:
                        c.insertText(value)
                        editor.setTextCursor(c)
                    finally:
                        self._virtual_input = False
            anchor = editor.viewport().mapToGlobal(editor.cursorRect().bottomRight())
        else:
            target = self.backend.probe()
            try:
                if not target:
                    raise ValueError()
                source, valid, write = self.backend.selected_passage(target)
            except Exception:
                self.notify("Выделите текст в доступном для правки поле и нажмите Ctrl + Alt + E.")
                return
            anchor = QPoint(target.x, target.y)
        self.writer.present(source, anchor, valid, write)

    def show(self):
        self.window.show()
        if self.settings.value("keyboard", False, bool):
            self.window.keys.setChecked(True)

    def restore(self):
        self.window.showNormal()
        self.window.raise_()
        self.window.activateWindow()
        self.window.editor.setFocus()

    def tray_click(self, reason):
        if reason in (QSystemTrayIcon.Trigger, QSystemTrayIcon.DoubleClick):
            self.restore()

    def tray_dictate(self):
        if sys.platform == "win32" and self.backend.available and not self.session:
            # Let the tray menu close and Windows return focus to the editor.
            QTimer.singleShot(120, self.hotkey)
        else:
            self.toggle_local()

    def mic_mode(self, enabled):
        self.settings.setValue("mic", enabled)
        if not self.session:
            self.hide_popup()
        if not self.backend.available:
            self.window.hint.setText(self.backend.reason)

    def open_dictionary(self):
        if self.session:
            return
        restore = self.keyboard and self.keyboard.isVisible()
        if restore:
            self.keyboard.hide()
        dialog = DictionaryDialog(self.personal, self.window)
        dialog.exec()
        dialog.deleteLater()
        if restore and self.window.keys.isChecked() and not self.session:
            self.keyboard.show()

    def keyboard_mode(self, enabled):
        if enabled and self.keyboard is None:
            self.keyboard = Keyboard(PREDICT, self.personal)
            self.keyboard.prepare_target = self.keyboard_target
            self.keyboard.visibility.connect(self.keyboard_visibility)
            self.keyboard.dismissed.connect(lambda: self.window.keys.setChecked(False))
            self.keyboard.typed.connect(self.insert)
            self.keyboard.special.connect(lambda key: self.insert("", key))
        if self.keyboard:
            self.keyboard.setVisible(enabled and not self.session)
        self.settings.setValue("keyboard", enabled)
        if enabled and self.window.isActiveWindow():
            self.window.editor.setFocus()
            self.local_keys_changed()

    def local_keys_changed(self):
        if (not self.session and self.keyboard and self.keyboard.isVisible()
                and self.window.isActiveWindow()):
            self.keyboard_target()

    def keyboard_target(self):
        # Revalidate synchronously before a tap, including the interval between timer ticks.
        local = self.window.isActiveWindow()
        if self.keys_target and (local or not self.backend.same_target(self.keys_target)):
            self.keyboard.clear_candidates()
            self.keys_target = None
        if local:
            c = self.window.editor.textCursor()
            if c.hasSelection():
                self.keyboard.local_context("")
            else:
                c.setPosition(max(0, c.position()-256), QTextCursor.KeepAnchor)
                self.keyboard.local_context(c.selectedText().replace("\u2029", "\n"))
        elif not self.keys_target:
            self.keyboard.clear_candidates()
            self.keys_target = self.backend.probe()

    def keyboard_visibility(self, visible):
        if self.models and not self.session and not self.quitting:
            if visible:
                self.models.prepare_speech()
            else:
                self.models.clear()

    def on_input(self, added):
        if (added and not self.session and self.keyboard and self.keyboard.isVisible()
                and self.models and self.window.neural.isChecked()):
            self.models.prepare_editor(self.model_path)

    def insert(self, text, key=None):
        if self.session or (self.keys_target and not self.backend.same_target(self.keys_target)):
            if self.keyboard:
                self.keyboard.reject_input()
            self.keys_target = None
            return
        w = self.window
        if w.isActiveWindow():
            w.editor.setFocus()
            if key:
                event = QKeyEvent(QEvent.KeyPress, getattr(Qt, "Key_" + ("Backspace" if key == "BackSpace" else key)),
                                  Qt.NoModifier)
                if key == "Tab":
                    w.editor.insertPlainText("\t")
                else:
                    self._virtual_input = True
                    try:
                        QApplication.sendEvent(w.editor, event)
                    finally:
                        self._virtual_input = False
            else:
                if (text in (" ", ".", ",", "?", "!", ";", ":")
                        and not (self.keyboard and self.keyboard.correcting)):
                    self.learning.boundary(virtual=True)
                w.editor.insertPlainText(text)
            return
        field = self.keys_target or self.backend.probe()
        if field:
            try:
                if key:
                    self.backend.press(field, key)
                else:
                    if not self.keyboard or not self.keyboard.external_key(self.backend, field, text):
                        self.backend.type_text(field, text)
                    self.on_input(len(text))
                return
            except (RuntimeError, OSError, ValueError):
                pass
        if self.keyboard:
            self.keyboard.reject_input()
        w.hint.setText("Выберите доступное поле ввода или вернитесь в редактор Клавдии.")

    def hide_popup(self):
        self.popup.hide()
        self.candidate = None
        self.resume_prompt = False

    def local_mic(self):
        if self.window.mic.isChecked() and not self.session:
            editor = self.window.editor
            point = editor.viewport().mapToGlobal(editor.cursorRect().bottomRight())
            self.candidate = None
            self.popup.show_at(point)

    def external_click(self):
        if (self.session or self.popup.pointer_down or not self.window.mic.isChecked()
                or self.window.isActiveWindow()):
            return
        self.candidate = self.backend.probe_click()
        if self.candidate:
            self.popup.show_at(QPoint(self.candidate.x, self.candidate.y))
        else:
            self.hide_popup()

    def poll(self):
        self.ticks += 1
        w = self.window
        if self.writer:
            if self.backend.available and getattr(self.backend, "edit_down", lambda: False)():
                self.edit_pressed = True
            elif self.edit_pressed and not self.backend.modifiers_down():
                self.edit_pressed = False
                self.open_passage()
            if self.writer.isVisible():
                if self.ticks % 10 == 0 and not self.writer.check():
                    self.writer.dismiss()
                return
        if self.backend.available:
            down = self.backend.shortcut_down()
            if down:
                self.combo_down = True
            elif self.combo_down and not self.backend.modifiers_down():
                self.combo_down = False
                self.hotkey()
        if self.session:
            if self.started and self.ticks % 6 == 0:
                elapsed = int(monotonic() - self.started)
                w.timer.setText(f"{elapsed // 60:02}:{elapsed % 60:02}")
                if self.live and not self.live_error and not self.session.cancelled:
                    if not self.backend.same_target(self.target):
                        self.interrupt("Поле ввода изменилось.")
                    elif not self.stopping:
                        self.popup.update_text(f"Слушаю · {w.timer.text()}")
            return
        if self.paused and self.ticks % 12 == 0:
            p = self.paused
            if monotonic() >= p.expires or (not p.target and not p.matches()):
                self.forget_pause()
            elif p.target:
                if not self.backend.same_target(p.target):
                    if self.resume_prompt:
                        self.hide_popup()
                elif not self.resume_prompt and not self.popup.pointer_down and p.matches():
                    self.show_resume()
                elif self.resume_prompt and not p.matches():
                    self.hide_popup()
        if self.review and self.review.isVisible():
            if self.review.underMouse():
                self.review.timeout.start()
            if self.ticks % 6 == 0 and not self.review.valid():
                self.review.dismiss()
        if w.mic.isChecked() and self.backend.clicked() and not self.popup.pointer_down:
            point = QCursor.pos()
            if not any(widget and widget.isVisible() and widget.frameGeometry().contains(point)
                       for widget in (self.popup, self.keyboard, self.review)):
                self.hide_popup()
                self.delay.start()
        if self.ticks % 9 == 0:
            if self.popup.isVisible():
                if self.candidate:
                    if not self.backend.same_target(self.candidate):
                        self.hide_popup()
                elif not w.isActiveWindow() or not w.editor.hasFocus():
                    self.hide_popup()
            if self.keyboard and self.keyboard.isVisible():
                if self.keys_target and not self.backend.same_target(self.keys_target):
                    self.keyboard.clear_candidates()
                    self.keys_target = None
                if not w.isActiveWindow() and not self.keys_target:
                    self.keys_target = self.backend.probe()
                    if self.keys_target or self.keyboard.has_context:
                        self.keyboard.clear_candidates()

    def hotkey(self):
        if self.session:
            self.stop()
        elif self.paused and self.paused.target and self.backend.same_target(self.paused.target):
            if self.paused.matches():
                self.resume()
            else:
                self.forget_pause()
                self.notify("Текст или курсор изменился. Для новой записи снова нажмите Ctrl + Alt + D.")
        elif self.window.isActiveWindow():
            self.toggle_local()
        else:
            field = self.backend.probe()
            if field:
                self.start(field)
            else:
                self.restore()
                self.window.hint.setText("Не удалось подтвердить поле ввода. Можно диктовать здесь.")

    def bubble_clicked(self):
        if self.session:
            self.stop()
        elif self.resume_prompt:
            self.resume()
        elif self.candidate:
            if self.backend.same_target(self.candidate):
                self.start(self.candidate)
            else:
                self.hide_popup()
        elif self.window.isActiveWindow():
            self.start()
        else:
            self.hide_popup()

    def toggle_local(self):
        if self.session:
            self.stop()
        elif self.paused and not self.paused.target:
            self.resume()
        else:
            if not self.window.isVisible():
                self.restore()
            self.start()

    def pause(self):
        if self.session and not self.stopping:
            self.pausing = True
            self.stop()

    def forget_pause(self):
        self.expiry.stop()
        if self.resume_prompt:
            self.hide_popup()
        if self.paused and not self.paused.target and not self.session:
            self.window.recording(False)
            self.window.abort.setText(" Отмена")
            self.window.abort.setToolTip("Отменить диктовку (Esc)")
        self.paused = None
        if not self.session:
            self.window.hint.setText(self.home_hint)

    def show_resume(self):
        p = self.paused
        if not p or not p.matches():
            return
        if p.target:
            self.candidate = p.target
            self.resume_prompt = True
            self.popup.offer_resume(QPoint(p.target.x, p.target.y))
        else:
            w = self.window
            w.action.setText(" Продолжить")
            w.action.setToolTip("Продолжить с последнего слова")
            w.action.setAccessibleName(w.action.toolTip())
            w.abort.setVisible(True)
            w.abort.setText(" Закрыть")
            w.abort.setToolTip("Завершить паузу и оставить текст")
            w.shortcut.hide()

    def resume(self):
        p = self.paused
        if not p or self.session:
            return
        if not p.matches() or (not p.target and not self.window.isActiveWindow()):
            self.hide_popup()
            if not p.target:
                self.forget_pause()
            self.notify("Вернитесь в то же поле и поставьте курсор после диктовки.")
            return
        self.start(p.target, resume=p)

    def remember_pause(self, text):
        if sys.platform != "win32":
            return False
        if self.live and hasattr(self.live, "can_resume"):
            # A lost target can only own the prefix that was actually delivered.
            text = self.live.text
        elif not self.draft or not self.draft.inserted:
            return False
        if not text.strip() or len(text) > 32000:
            return False
        revision = self.draft.editor.document().revision() if self.draft else 0
        self.paused = PausedVoice(text, self.target, self.live, self.draft, revision, monotonic() + 300)
        self.expiry.start()
        return True

    def start(self, target=None, *, resume=None):
        if self.session:
            return
        if (self.keyboard and self.keyboard.isVisible() and
                (not target and self.window.isActiveWindow() or
                 target and self.keys_target and self.backend.same_target(self.keys_target))
                and not self.keyboard.before_dictation()):
            return
        if resume is not None and (resume is not self.paused or not resume.matches()):
            return
        if (resume is None and self.paused and bool(target) == bool(self.paused.target)
                and self.paused.matches()):
            self.resume()
            return
        if self.writer:
            self.writer.dismiss()
            if self.writer.draining is not None:
                self.notify("Микрофон освобождается. Повторите через секунду.")
                return
        if self.review:
            self.review.dismiss()
        self.delay.stop()
        self.hide_popup()
        w = self.window
        self.live_error = None
        self.stopping = False
        try:
            self.live = resume.live if resume else self.backend.begin_live(target) if target else None
        except (RuntimeError, OSError, ValueError):
            self.notify("Поле ввода изменилось. Выберите его снова.")
            return
        self.forget_pause()
        self.pausing = False
        self.prior = resume.text if resume else ""
        self.target = target
        self.draft = resume.draft if resume else None if target else Draft(w.editor)
        self.started = 0
        w.timer.setText("00:00")
        w.hint.setText("Подключаю микрофон…")
        w.recording(True)
        w.abort.setText(" Отмена")
        w.abort.setToolTip("Отменить диктовку (Esc)")
        w.tray_button.setEnabled(False)
        # The mic temporarily takes over the virtual keyboard until recording ends.
        session = self.session = self.session_factory(self.engine)
        if self.keyboard:
            self.keyboard.clear_candidates()
            self.keyboard.hide()
        if target:
            self.popup.show_at(QPoint(target.x, target.y), True)
            if not hasattr(self.live, "can_resume"):
                self.popup.pause.hide()
                w.pause.hide()
            self.popup.update_text("Подключаю микрофон…")
            if self.live:
                self.popup.abort.setToolTip("Отменить диктовку" if self.live.editable else
                                          "Остановить запись без удаления введённых слов")
        if self.models and isinstance(session, Session):
            self.models.prepare_speech()
            session.load_engine = self.models.speech
        if (self.models and self.style != "literal" and isinstance(session, Session)
                and (not self.live or self.live.editable)):
            session.personalize = self.personal.for_dictation()
        if (self.model_path and self.style != "literal" and w.neural.isChecked() and w.fillers.isChecked()
                and (not self.live or self.live.editable) and isinstance(session, Session)):
            session.polish = Polish(self.models.editor(self.model_path), session.editor_status.emit,
                                    repairs=w.repairs.isChecked())
            session.editor_status.connect(self.editor_status)
            session.finalizing.connect(self.finalizing)
        session.opened.connect(self.opened)
        session.level.connect(w.meter.sample)
        session.partial.connect(self.preview)
        session.finished.connect(self.finished)
        session.start()

    def editor_status(self, message):
        if self.sender() is self.session and not self.stopping:
            self.window.hint.setText(f"Идёт диктовка · {message}")

    def finalizing(self):
        if self.sender() is self.session and not self.live_error and not self.session.cancelled:
            self.window.hint.setText("Сокращаю последнюю фразу…")
            if self.target:
                self.popup.update_text("Завершаю правку…")

    def opened(self):
        if self.stopping:
            return
        self.started = monotonic()
        self.window.hint.setText("Идёт диктовка. Нажмите «Готово», чтобы завершить.")
        if self.target:
            self.popup.update_text("Слушаю…")

    def preview(self, text):
        if not self.session or self.sender() not in (None, self.session):
            return
        text = continuation(self.prior, text)
        if self.live:
            if self.stopping or not text or self.backend.modifiers_down():
                return
            try:
                self.live.update(text)
            except (RuntimeError, OSError, ValueError) as exc:
                self.interrupt(str(exc))
        elif self.target:
            self.popup.update_text(text)
        elif self.draft:
            self.draft.update(text)

    def interrupt(self, message):
        # Latch a lost target for the entire session, even if focus comes back.
        self.live_error = message or "Поле ввода недоступно."
        if getattr(self.session, "polish", None):
            self.session.polish.cancel()
        self.stop()

    def notify(self, message):
        self.window.hint.setText(message)
        if self.tray and not self.window.isActiveWindow():
            self.tray.showMessage("Клавдия", message)

    def stop(self, cancel=False):
        if self.session:
            self.stopping = True
            self.window.action.setEnabled(False)
            self.window.pause.setEnabled(False)
            self.popup.pause.setEnabled(False)
            self.popup.mic.setEnabled(False)
            if self.live:
                self.popup.update_text("Завершаю…")
            self.window.hint.setText("Завершаю диктовку…")
            self.session.stop(cancel)

    def cancel(self):
        if self.paused:
            self.forget_pause()
            return
        if self.writer:
            self.writer.dismiss()
        if self.review:
            self.review.dismiss()
        self.stop(True)

    def finish_live(self, task, text):
        live = self.live
        if task.cancelled:
            if not self.live_error:
                try:
                    live.cancel()
                except (RuntimeError, OSError, ValueError):
                    self.notify("Запись остановлена. Введённый текст остался в поле.")
            return
        if not text:
            self.notify(task.error or "Речь не распознана. Проверьте микрофон.")
            return
        if self.live_error or task.error:
            message = self.live_error or task.error
        else:
            try:
                # Without verifiable ranges, cleanup may affect only unsent text.
                if not live.editable and not text.startswith(live.text):
                    text = task.text
                live.update(text)
                return True
            except (RuntimeError, OSError, ValueError) as exc:
                message = str(exc)
        # Don't activate our window over a document the user switched to.
        # Keep a recovery copy only when some words may be missing.
        if text != live.text:
            self.window.editor.appendPlainText(text)
            message += " Копия диктовки доступна в Клавдии."
        self.notify(message)

    def offer_style(self, source):
        if self.live:
            target, live = self.target, self.live
            self.writer.present(source, self.popup.pos(), lambda: self.backend.same_target(target),
                                live.update, self.style)
        elif self.draft:
            draft = self.draft
            edit = draft.editor
            revision = edit.document().revision()
            def valid():
                cursor = edit.textCursor()
                return (self.window.isActiveWindow() and revision == edit.document().revision()
                        and not cursor.hasSelection() and cursor.position() == draft.end)
            anchor = edit.viewport().mapToGlobal(edit.cursorRect().bottomRight())
            self.writer.present(source, anchor, valid, draft.update, self.style)

    def offer_repairs(self, source, changes):
        if self.live:
            target, live = self.target, self.live
            def valid():
                return self.backend.same_target(target)
            # WindowsLive.update checks the exact dictated range before selecting it.
            self.review.present(source, changes, target, self.popup.pos(), valid, live.update)
        elif self.draft:
            draft = self.draft
            editor = draft.editor
            revision = editor.document().revision()
            def valid():
                cursor = editor.textCursor()
                return (self.window.isVisible() and self.window.isActiveWindow()
                        and editor.document().revision() == revision
                        and not cursor.hasSelection() and cursor.position() == draft.end)
            def write(text):
                nonlocal revision
                draft.update(text)
                revision = editor.document().revision()
            point = editor.viewport().mapToGlobal(editor.cursorRect().bottomRight())
            self.review.present(source, changes, None, point, valid, write)

    def finished(self):
        task = self.session
        style_preview = bool(self.writer and self.style in ("summary", "business", "short") and
                             not self.pausing and not self.live_error and not task.cancelled and not task.error and task.text and
                             (self.draft or self.live and self.live.editable))
        self.engine = None if self.models else task.engine
        if self.models and isinstance(task, Session):
            task.engine = None
            if task.error or self.quitting or not self.window.keys.isChecked() and not style_preview:
                self.models.clear()
        self.session = None
        task.deleteLater()
        self.hide_popup()
        if self.quitting:
            self.app.quit()
            return
        w = self.window
        w.recording(False)
        if sys.platform == "win32":
            self.refresh_model()
        w.tray_button.setEnabled(True)
        w.hint.setText(self.home_hint)
        text = task.text
        # On a recording error, text may still be a partial hypothesis.
        if text and self.style != "literal" and not task.cancelled and not task.error and w.fillers.isChecked():
            text = getattr(task, "cleaned", None) or clean_dictation(text) or text
            if getattr(task, "polish", None) and task.polish.failed:
                w.hint.setText("Qwen недоступен. Для оставшихся фраз применена обычная очистка.")
        review = getattr(getattr(task, "polish", None), "review", None)
        if self.prior:
            text = continuation(self.prior, text)
            # Repair offsets belong only to the latest audio segment.
            review = None
        pausable = not task.cancelled and (self.pausing or task.error or self.live_error)
        removed = False
        if (text and self.writer and self.style != "literal" and not self.pausing and not task.cancelled and
                not task.error and not self.live_error and (not self.live or self.live.editable)):
            formatted = format_spoken(text, **{key: self.settings.value("voice_" + key, key == "terms", bool)
                                             for key in ("commands", "terms", "lists", "paragraphs")})
            if formatted != text:
                text = formatted
                review = None
                removed = not text.strip()
        if task.cancelled or pausable:
            review = None
        if task.cancelled and self.prior:
            try:
                if not self.live_error:
                    (self.live or self.draft).update(self.prior)
            except (RuntimeError, ValueError, OSError):
                self.notify("Поле изменилось. Введённые слова остались в поле.")
        elif removed:
            try:
                (self.live or self.draft).cancel()
                w.hint.setText("Предложение удалено.")
            except (RuntimeError, ValueError, OSError):
                self.notify("Поле изменилось. Удаление отменено.")
        elif self.live:
            if self.finish_live(task, text):
                if style_preview:
                    self.offer_style(text)
                elif review:
                    self.offer_repairs(*review)
        elif task.cancelled or not text:
            if self.draft:
                self.draft.cancel()
            if not task.cancelled:
                w.hint.setText(task.error or "Речь не распознана. Проверьте микрофон и повторите.")
                if self.target:
                    self.restore()
        elif self.target:
            try:
                if task.error:
                    raise RuntimeError(task.error)
                self.backend.type_text(self.target, text)
            except (RuntimeError, OSError, ValueError):
                w.editor.appendPlainText(text)
                self.restore()
                w.hint.setText(task.error or "Не удалось подтвердить вставку. Текст оставлен здесь.")
        else:
            self.draft.update(text)
            if style_preview:
                self.offer_style(text)
            elif review:
                self.offer_repairs(*review)
            if task.error:
                w.hint.setText(task.error)
        if style_preview and not self.writer.lease and not w.keys.isChecked():
            self.models.clear()
        if pausable and self.remember_pause(text):
            w.hint.setText("Пауза до 5 минут. Продолжить можно в том же поле.")
            self.show_resume()
        self.pausing = False
        self.prior = ""
        was_live = self.live is not None
        self.target = self.draft = self.live = self.live_error = None
        self.stopping = False
        if self.keyboard and w.keys.isChecked():
            self.keyboard.show()
        if not was_live:
            w.editor.setFocus()

    def exit(self):
        self.quitting = True
        self.clock.stop()
        if self.session:
            self.stop(True)
        else:
            self.app.quit()

    def shutdown(self):
        self.forget_pause()
        if self.writer:
            self.writer.dismiss()
        if self.review:
            self.review.dismiss()
        if self.session:
            self.session.stop(True)
            self.session.wait()
        if self.models:
            self.models.clear()
        if self.writer and self.writer.draining is not None:
            # The event loop is exiting. Clearing the pool first wakes sessions
            # waiting for speech warm-up without blocking ordinary dismissals.
            self.writer.draining.wait()
        if self.tray:
            self.tray.hide()
        self.settings.sync()
