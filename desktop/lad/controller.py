"""Connect dictation to the local editor or one specific, verified external field."""
import sys
from time import monotonic

from PySide6.QtCore import QObject, QPoint, QSettings, QTimer, Qt, QEvent
from PySide6.QtGui import QCursor, QKeyEvent, QKeySequence, QShortcut, QTextCursor
from PySide6.QtWidgets import QApplication, QMenu, QSystemTrayIcon

from .assets import PREDICT
from .audio import Session
from .fillers import clean_dictation
from .keyboard import Keyboard
from .targets import create_backend
from .ui import Bubble, COMBO, Window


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
        self.session_factory = session_factory
        self.window = w = Window()
        self.popup = Bubble(settings=self.settings)
        self.keyboard = self.engine = self.session = self.draft = None
        self.live = self.live_error = None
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
        w.cancel.connect(self.cancel)
        w.closing.connect(self.exit)
        w.editor.clicked.connect(self.local_mic)
        w.mic.setChecked(self.settings.value("mic", False, bool))
        w.mic.toggled.connect(self.mic_mode)
        w.keys.toggled.connect(self.keyboard_mode)
        w.fillers.setChecked(self.settings.value("remove_fillers", True, bool))
        w.fillers.toggled.connect(lambda enabled: self.settings.setValue("remove_fillers", enabled))
        self.popup.mic.clicked.connect(self.bubble_clicked)
        self.popup.abort.clicked.connect(self.cancel)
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

    def keyboard_mode(self, enabled):
        if enabled and self.keyboard is None:
            self.keyboard = Keyboard(PREDICT)
            self.keyboard.dismissed.connect(lambda: self.window.keys.setChecked(False))
            self.keyboard.typed.connect(self.insert)
            self.keyboard.special.connect(lambda key: self.insert("", key))
        if self.keyboard:
            self.keyboard.setVisible(enabled and not self.session)
        self.settings.setValue("keyboard", enabled)
        if enabled and self.window.isActiveWindow():
            self.window.editor.setFocus()

    def insert(self, text, key=None):
        if self.session:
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
                    QApplication.sendEvent(w.editor, event)
            else:
                w.editor.insertPlainText(text)
            return
        field = self.backend.probe()
        if field:
            try:
                if key:
                    self.backend.press(field, key)
                else:
                    self.backend.type_text(field, text)
                return
            except (RuntimeError, OSError, ValueError):
                pass
        w.hint.setText("Выберите доступное поле ввода или вернитесь в редактор Клавдии.")

    def hide_popup(self):
        self.popup.hide()
        self.candidate = None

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
                if self.live and not self.stopping:
                    if not self.backend.same_target(self.target):
                        self.interrupt("Поле ввода изменилось.")
                    else:
                        self.popup.update_text(f"Слушаю · {w.timer.text()}")
            return
        if w.mic.isChecked() and self.backend.clicked() and not self.popup.pointer_down:
            point = QCursor.pos()
            if not any(widget and widget.isVisible() and widget.frameGeometry().contains(point)
                       for widget in (self.popup, self.keyboard)):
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
                    if self.keys_target:
                        self.keyboard.clear_candidates()

    def hotkey(self):
        if self.session:
            self.stop()
        elif self.window.isActiveWindow():
            self.start()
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
        else:
            if not self.window.isVisible():
                self.restore()
            self.start()

    def start(self, target=None):
        if self.session:
            return
        self.delay.stop()
        self.hide_popup()
        w = self.window
        self.live_error = None
        self.stopping = False
        try:
            self.live = self.backend.begin_live(target) if target else None
        except (RuntimeError, OSError, ValueError):
            self.notify("Поле ввода изменилось. Выберите его снова.")
            return
        self.target = target
        self.draft = None if target else Draft(w.editor)
        self.started = 0
        w.timer.setText("00:00")
        w.hint.setText("Подключаю микрофон…")
        w.recording(True)
        w.tray_button.setEnabled(False)
        if self.keyboard:
            self.keyboard.clear_candidates()
            self.keyboard.hide()
        if target:
            self.popup.show_at(QPoint(target.x, target.y), True)
            self.popup.update_text("Подключаю микрофон…")
            if self.live:
                self.popup.abort.setToolTip("Отменить диктовку" if self.live.editable else
                                          "Остановить запись без удаления введённых слов")
        session = self.session = self.session_factory(self.engine)
        session.opened.connect(self.opened)
        session.level.connect(w.meter.sample)
        session.partial.connect(self.preview)
        session.finished.connect(self.finished)
        session.start()

    def opened(self):
        if self.stopping:
            return
        self.started = monotonic()
        self.window.hint.setText("Идёт диктовка. Нажмите «Готово», чтобы завершить.")
        if self.target:
            self.popup.update_text("Слушаю…")

    def preview(self, text):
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
        self.stop()

    def notify(self, message):
        self.window.hint.setText(message)
        if self.tray and not self.window.isActiveWindow():
            self.tray.showMessage("Клавдия", message)

    def stop(self, cancel=False):
        if self.session:
            self.stopping = True
            self.window.action.setEnabled(False)
            self.popup.mic.setEnabled(False)
            if self.live:
                self.popup.update_text("Завершаю…")
            self.window.hint.setText("Завершаю диктовку…")
            self.session.stop(cancel)

    def cancel(self):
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
                return
            except (RuntimeError, OSError, ValueError) as exc:
                message = str(exc)
        # Don't activate our window over a document the user switched to.
        # Keep a recovery copy only when some words may be missing.
        if text != live.text:
            self.window.editor.appendPlainText(text)
            message += " Копия диктовки доступна в Клавдии."
        self.notify(message)

    def finished(self):
        task = self.session
        self.engine = task.engine
        self.session = None
        task.deleteLater()
        self.hide_popup()
        if self.quitting:
            self.app.quit()
            return
        w = self.window
        w.recording(False)
        w.tray_button.setEnabled(True)
        w.hint.setText(self.home_hint)
        text = task.text
        # On a recording error, text may still be a partial hypothesis.
        if text and not task.cancelled and not task.error and w.fillers.isChecked():
            text = clean_dictation(text) or text
        if self.live:
            self.finish_live(task, text)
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
            if task.error:
                w.hint.setText(task.error)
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
        if self.session:
            self.session.stop(True)
            self.session.wait()
        if self.tray:
            self.tray.hide()
        self.settings.sync()
