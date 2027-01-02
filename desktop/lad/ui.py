"""Widgets for the main editor and the non-activating, floating mic."""
import sys
from collections import deque

from PySide6.QtCore import QEvent, QPoint, QRectF, QSize, QTimer, Qt, Signal
from PySide6.QtGui import (QColor, QKeySequence, QPainter,
                           QPalette, QShortcut)
from PySide6.QtWidgets import (QApplication, QCheckBox, QFrame, QHBoxLayout,
                               QLabel, QPlainTextEdit, QPushButton, QVBoxLayout, QWidget)

from . import APP_NAME, __version__
from .art import INK, LOGO, MINT, MUTED, PINK, icon, render

COMBO = "⌃ ⌥ D" if sys.platform == "darwin" else "Ctrl + Alt + D"
SHEET = """
QWidget { color: #f4f7ff; font-size: 14px; }
#home { background-color: #101620; }
#name { font-size: 24px; font-weight: 700; }
#subtitle { font-size: 16px; color: #a7b5c9; }
#hint, #counter, #shortcut { font-size: 13px; color: #a7b5c9; }
#local { font-size: 13px; color: #8ce5cf; }
#time { font-size: 16px; font-weight: 600; }
#card, #bubble { background: #192231; border: 1px solid #2a3649; border-radius: 18px; }
#bubble { border: 1px solid #48586b; }
QPlainTextEdit { border: none; background: transparent; font-size: 19px;
 selection-background-color: #255e59; selection-color: white; }
QScrollBar:vertical { border: 0; width: 8px; background: transparent; }
QScrollBar::handle:vertical { background: #40516a; border-radius: 4px; min-height: 20px; }
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical { height: 0; }
QPushButton { border: 0; border-radius: 9px; color: #c4d0e2; padding: 6px 9px; }
QPushButton:hover { background: #303e52; }
QPushButton:pressed { background: #374961; }
QPushButton:focus { border: 1px solid #61ebc6; }
QPushButton:disabled { color: #74839b; }
QPushButton#action { font-weight: 650; font-size: 16px; border-radius: 15px;
 background: #61ebc6; color: #10231f; padding: 0 16px; }
QPushButton#action:hover, QPushButton#float:hover { background: #90f5d8; }
QPushButton#action[active="true"] { background: #ff8a8f; color: #30191c; }
QPushButton#action[active="true"]:hover { background: #ffa6a9; }
QPushButton#float { border-radius: 21px; background: #61ebc6; padding: 0; }
QPushButton#float[active="true"] { background: #ff8a8f; }
QPushButton#float[active="true"]:hover { background: #ffa6a9; }
QMenu { background: #192231; border: 1px solid #40516a; padding: 6px; }
QMenu::item { padding: 7px 14px; }
QMenu::item:selected { background: #31516a; }
QToolTip { color: #f4f7ff; background: #223046; border: 1px solid #40516a; padding: 5px; }
"""


def row(parent=None, margin=0, spacing=8):
    box = QHBoxLayout(parent)
    box.setSpacing(spacing)
    box.setContentsMargins(margin, margin, margin, margin)
    return box


def label(text, name=""):
    widget = QLabel(text)
    widget.setTextFormat(Qt.PlainText)
    widget.setObjectName(name)
    return widget


def glyph(name, color=MUTED, size=19):
    widget = label("")
    widget.setPixmap(icon(name, color).pixmap(size, size))
    return widget


def button(name, tip, title="", color=MUTED):
    widget = QPushButton(icon(name, color), title)
    widget.setAccessibleName(tip)
    widget.setToolTip(tip)
    widget.setIconSize(QSize(18, 18))
    widget.setCursor(Qt.PointingHandCursor)
    return widget


class Switch(QCheckBox):
    def __init__(self, title):
        super().__init__()
        self.setAccessibleName(title)
        self.setFixedSize(40, 24)
        self.setCursor(Qt.PointingHandCursor)

    def hitButton(self, pos):
        return self.rect().contains(pos)

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        on = self.isChecked() and self.isEnabled()
        p.setPen(QColor("#f4f7ff") if self.hasFocus() else Qt.NoPen)
        p.setBrush(QColor(MINT if on else "#3c4a60"))
        p.drawRoundedRect(QRectF(1, 1, 38, 22), 11, 11)
        p.setPen(Qt.NoPen)
        p.setBrush(QColor(INK if on else "#dce4f2"))
        p.drawEllipse(20 if on else 4, 4, 16, 16)
        p.end()


class Meter(QWidget):
    def __init__(self):
        super().__init__()
        self.buffer = deque(maxlen=128)
        self.setFixedHeight(40)
        self.setMinimumWidth(70)

    def sample(self, value):
        self.buffer.append(value)
        self.update()

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        p.setPen(Qt.NoPen)
        count = self.width() // 6
        for i in range(count):
            value = self.buffer[-i-1] if i < len(self.buffer) else 0
            height = 3 + value ** .7 * 33
            p.setBrush(QColor(MINT if value > 0.006 else "#485b70"))
            p.drawRoundedRect(QRectF(self.width()-i*6-4, 20-height/2, 3, height), 1.5, 1.5)
        p.end()


class Editor(QPlainTextEdit):
    clicked = Signal()

    def mouseReleaseEvent(self, event):
        super().mouseReleaseEvent(event)
        if event.button() == Qt.LeftButton:
            self.clicked.emit()


class Window(QWidget):
    closing = Signal()
    cancel = Signal()

    def __init__(self):
        super().__init__()
        self.setObjectName("home")
        self.setWindowTitle(f"{APP_NAME} · Диктовка")
        self.resize(660, 564)
        self.setMinimumSize(562, 454)
        root = QVBoxLayout(self)
        root.setContentsMargins(24, 21, 24, 15)
        root.setSpacing(16)

        header = row(spacing=11)
        logo = label("")
        mark = render(LOGO, 111)
        mark.setDevicePixelRatio(3)
        logo.setPixmap(mark)
        header.addWidget(logo)
        name = label(APP_NAME, "name")
        name.setToolTip(f"{APP_NAME} {__version__}")
        header.addWidget(name)
        header.addWidget(label("Диктовка", "subtitle"))
        header.addStretch()
        header.addWidget(glyph("lock", "#8ce5cf", 16))
        header.addWidget(label("На устройстве", "local"))
        self.tray_button = button("tray", "Свернуть в трей")
        header.addWidget(self.tray_button)
        root.addLayout(header)

        card = QFrame()
        card.setObjectName("card")
        body = QVBoxLayout(card)
        body.setContentsMargins(18, 14, 14, 11)
        self.editor = Editor()
        self.editor.setAccessibleName("Диктовка")
        self.editor.setPlaceholderText("Нажмите «Начать» и говорите…")
        palette = self.editor.palette()
        palette.setColor(QPalette.PlaceholderText, QColor("#97a8bf"))
        self.editor.setPalette(palette)
        self.editor.setTabChangesFocus(True)
        body.addWidget(self.editor, 1)
        toolbar = row(spacing=5)
        self.counter = label("", "counter")
        self.copy = button("copy", "Скопировать весь текст", " Копировать")
        self.clear = button("trash", "Очистить текст")
        toolbar.addWidget(self.counter)
        toolbar.addStretch()
        if sys.platform == "win32":
            self.writing = button("check", "Редактировать выделение или текст Клавдии · Ctrl + Alt + E", " ИИ-редактор")
            toolbar.addWidget(self.writing)
        toolbar.addWidget(self.copy)
        toolbar.addWidget(self.clear)
        body.addLayout(toolbar)
        root.addWidget(card, 1)
        self.editor.textChanged.connect(self.count)
        self.copy.clicked.connect(self.copy_all)
        self.clear.clicked.connect(self.erase)
        self.count()

        controls = row(spacing=15)
        self.action = button("mic", "Начать диктовку", " Начать", INK)
        self.action.setObjectName("action")
        self.action.setIconSize(QSize(23, 23))
        self.action.setFixedSize(162, 54)
        controls.addWidget(self.action)
        self.timer = label("00:00", "time")
        controls.addWidget(self.timer)
        self.meter = Meter()
        controls.addWidget(self.meter, 1)
        self.shortcut = label(COMBO, "shortcut")
        self.abort = button("close", "Отменить диктовку (Esc)", " Отмена")
        self.abort.hide()
        self.abort.clicked.connect(self.cancel.emit)
        QShortcut(QKeySequence("Escape"), self, activated=self.cancel.emit)
        self.pause = QPushButton("Пауза")
        self.pause.setToolTip("Приостановить диктовку на срок до пяти минут")
        self.pause.hide()
        controls.addWidget(self.pause)
        controls.addWidget(self.shortcut)
        controls.addWidget(self.abort)
        root.addLayout(controls)
        modes = row(spacing=22)
        self.mic = self.option(modes, "cursor", "Микрофон у курсора",
                               "Показать микрофон после щелчка в текстовом поле")
        self.keys = self.option(modes, "keys", "Экранная клавиатура",
                                "Открыть плавающую клавиатуру со свайпом")
        root.addLayout(modes)
        cleanup = row(spacing=22)
        self.fillers = self.option(cleanup, "filter", "Убирать слова-паразиты",
                                   "Убирать запинки и лишние вводные слова в диктовке")
        if sys.platform == "win32":
            model = row(spacing=4)
            self.model_button = QPushButton("Выбрать Qwen…")
            self.model_button.setCursor(Qt.PointingHandCursor)
            self.neural = Switch("Сокращать речь с Qwen")
            self.neural.setToolTip("Сокращать готовые предложения во время диктовки. "
                                   "Qwen загружается при первом вводе с клавиатуры или начале записи. "
                                   "Работает при включённом удалении слов-паразитов.")
            model.addWidget(self.model_button)
            model.addStretch()
            model.addWidget(self.neural)
            cleanup.addLayout(model, 1)
        root.addLayout(cleanup)
        if sys.platform == "win32":
            repairs = row(spacing=22)
            self.repairs = self.option(repairs, "check", "Исправлять оговорки",
                                       "Включите сокращение с Qwen. После диктовки каждую замену можно отменить отдельно.")
            self.styles = QPushButton("Стиль и команды")
            self.styles.setToolTip("Стиль диктовки, форматирование и голосовые команды")
            self.dictionary = QPushButton("Словарь")
            self.dictionary.setToolTip("Личный словарь и обучение")
            for item in (self.styles, self.dictionary):
                item.setCursor(Qt.PointingHandCursor)
                item.setStyleSheet("QPushButton {background:#233147; color:#b7f4e4; padding:7px 9px;} "
                                   "QPushButton:hover {background:#304861;}")
            buttons = row(spacing=5)
            buttons.addWidget(self.styles, 1)
            buttons.addWidget(self.dictionary)
            repairs.addLayout(buttons, 1)
            root.addLayout(repairs)
        self.hint = label("", "hint")
        self.hint.setWordWrap(True)
        self.hint.setMinimumHeight(34)
        root.addWidget(self.hint)
        self.editor.setFocus()

    def option(self, layout, name, title, tip):
        part = row()
        switch = Switch(title)
        switch.setToolTip(tip)
        part.addWidget(glyph(name))
        text = label(title)
        text.setToolTip(tip)
        part.addWidget(text)
        part.addStretch()
        part.addWidget(switch)
        layout.addLayout(part, 1)
        return switch

    def count(self):
        self.counter.setText(f"Слов  ·  {len(self.editor.toPlainText().split())}")
        available = not self.editor.document().isEmpty() and not self.editor.isReadOnly()
        self.copy.setEnabled(available)
        self.clear.setEnabled(available)

    def copy_all(self):
        QApplication.clipboard().setText(self.editor.toPlainText())
        self.copy.setText(" Готово")
        self.copy.setIcon(icon("check", MINT))
        QTimer.singleShot(1400, self.reset_copy)

    def reset_copy(self):
        self.copy.setText(" Копировать")
        self.copy.setIcon(icon("copy"))

    def erase(self):
        self.editor.selectAll()
        self.editor.insertPlainText("")
        self.editor.setFocus()

    def recording(self, active):
        self.action.setText(" Готово" if active else " Начать")
        self.action.setIcon(icon("stop" if active else "mic", INK))
        self.action.setToolTip("Закончить диктовку" if active else "Начать диктовку")
        self.action.setAccessibleName(self.action.toolTip())
        self.action.setProperty("active", active)
        self.action.style().polish(self.action)
        self.action.setEnabled(True)
        self.shortcut.setHidden(active)
        self.abort.setVisible(active)
        self.pause.setVisible(active and sys.platform == "win32")
        self.pause.setEnabled(True)
        self.editor.setReadOnly(active)
        self.fillers.setEnabled(not active)
        if sys.platform == "win32":
            self.model_button.setEnabled(not active)
            self.neural.setEnabled(not active and self.fillers.isChecked())
            self.repairs.setEnabled(not active)
            for item in (self.styles, self.writing, self.dictionary):
                item.setEnabled(not active)
        self.editor.setPlaceholderText("Слушаю…" if active else "Нажмите «Начать» и говорите…")
        self.meter.buffer.clear()
        self.meter.update()
        self.count()

    def closeEvent(self, event):
        event.ignore()
        self.closing.emit()


class Bubble(QWidget):
    """A non-activating mic that follows the caret until dragged into place."""
    _POSITION = "mic_position"
    _DRAG_TIP = "Перетащите микрофон мышью. Правый щелчок вернёт его к курсору."
    _IDLE_WIDTH = 48

    def __init__(self, settings=None, *, draggable=None):
        super().__init__(None, Qt.Tool | Qt.FramelessWindowHint |
                         Qt.WindowStaysOnTopHint | Qt.WindowDoesNotAcceptFocus)
        self.setAttribute(Qt.WA_ShowWithoutActivating)
        if sys.platform == "darwin":
            self.setAttribute(Qt.WA_MacAlwaysShowToolWindow)
        self.setAttribute(Qt.WA_TranslucentBackground)
        self.setFocusPolicy(Qt.NoFocus)
        self.point = QPoint()
        self.live = False
        if draggable is None:
            draggable = sys.platform == "win32"
        self.draggable = draggable
        self.settings = settings if draggable else None
        saved = self.settings.value(self._POSITION) if self.settings is not None else None
        self._pin = saved if isinstance(saved, QPoint) else None
        self._mic_offset = QPoint()
        self._press = None
        self._dragging = False
        frame = row(self)
        self.card = QFrame()
        frame.addWidget(self.card)
        self.bar = row(self.card, 3, 6)
        self.mic = button("mic", "Диктовать сюда", color=INK)
        self.mic.setObjectName("float")
        self.mic.setFixedSize(42, 42)
        self.mic.setIconSize(QSize(23, 23))
        self.preview = label("")
        if not draggable:
            self.preview.setFixedWidth(236)
        self.abort = button("close", "Отменить")
        self.pause = QPushButton("Пауза")
        self.pause.setToolTip("Приостановить диктовку")
        self.pause.hide()
        for w in (self.mic, self.abort, self.pause):
            w.setFocusPolicy(Qt.NoFocus)
        self.bar.addWidget(self.mic)
        self.bar.addWidget(self.preview, 1 if draggable else 0)
        self.bar.addWidget(self.pause)
        self.bar.addWidget(self.abort)
        if draggable:
            self.card.setCursor(Qt.OpenHandCursor)
            self.card.setToolTip(self._DRAG_TIP)
            for widget in (self, self.card, self.mic, self.preview):
                widget.installEventFilter(self)

    @property
    def pointer_down(self):
        return self._press is not None

    def _clamp(self, point, region):
        # QRect.right()/bottom() are inclusive. Screen origins can be negative.
        return QPoint(max(region.left(), min(point.x(), region.right() + 1 - self.width())),
                      max(region.top(), min(point.y(), region.bottom() + 1 - self.height())))

    def _place(self):
        pin = self._pin
        screen = QApplication.screenAt(pin + QPoint(24, 25)) if pin is not None else None
        if screen is None:
            # The saved display may have been detached.
            screen = QApplication.screenAt(self.point) or QApplication.primaryScreen()
            pin = self.point + QPoint(8, 10)
            if pin.y() + self.height() > screen.availableGeometry().bottom() + 1:
                pin.setY(self.point.y() - self.height() - 32)
        region = screen.availableGeometry()
        if self.width() > region.width():
            self.setFixedWidth(region.width())
        # Grow the status bar leftwards near the right edge so the stop button
        # stays under the pointer that started dictation.
        extra = self.width() - self._IDLE_WIDTH
        flip = pin.x() + self.width() > region.right() + 1 and pin.x() - extra >= region.left()
        self._mic_offset = QPoint(extra if flip else 0, 0)
        direction = QHBoxLayout.Direction
        self.bar.setDirection(direction.RightToLeft if flip else direction.LeftToRight)
        self.move(self._clamp(pin - self._mic_offset, region))

    def _end_drag(self):
        if not self.pointer_down:
            return
        self._press = None
        self._dragging = False
        self.mic.setDown(False)
        self.mic.setCursor(Qt.PointingHandCursor)
        self.card.setCursor(Qt.OpenHandCursor)

    def hideEvent(self, event):
        self._end_drag()
        super().hideEvent(event)

    def eventFilter(self, widget, event):
        kind = event.type()
        if kind == QEvent.UngrabMouse or (kind == QEvent.MouseMove and not event.buttons() & Qt.LeftButton):
            self._end_drag()
            return False
        if kind == QEvent.MouseButtonPress:
            if event.button() == Qt.RightButton:
                self._end_drag()
                self._pin = None
                if self.settings is not None:
                    self.settings.remove(self._POSITION)
                self._place()
                return True
            if event.button() == Qt.LeftButton:
                self._press = event.globalPosition().toPoint()
                self._origin = self.pos()
                self.mic.setDown(widget is self.mic)
                return True
        if not self.pointer_down or kind not in (QEvent.MouseMove, QEvent.MouseButtonRelease):
            return False
        if kind == QEvent.MouseButtonRelease and event.button() != Qt.LeftButton:
            return False

        point = event.globalPosition().toPoint()
        delta = point - self._press
        if not self._dragging and delta.manhattanLength() >= QApplication.startDragDistance():
            self._dragging = True
            self.mic.setDown(False)
            self.mic.setCursor(Qt.ClosedHandCursor)
            self.card.setCursor(Qt.ClosedHandCursor)
        if self._dragging:
            screen = QApplication.screenAt(point) or self.screen()
            self.move(self._clamp(self._origin + delta, screen.availableGeometry()))
        if kind == QEvent.MouseButtonRelease:
            if self._dragging:
                self._pin = self.pos() + self._mic_offset
                if self.settings is not None:
                    self.settings.setValue(self._POSITION, self._pin)
            click = self.mic.isDown() and self.mic.rect().contains(self.mic.mapFromGlobal(point))
            self._end_drag()
            if click:
                self.mic.click()
        return True

    def show_at(self, anchor, live=False):
        self._end_drag()
        self.live, self.point = live, anchor
        self.preview.setVisible(live)
        self.abort.setVisible(live)
        self.abort.setToolTip("Отменить диктовку")
        self.pause.setVisible(live and self.draggable)
        self.pause.setEnabled(True)
        self.mic.setEnabled(True)
        self.mic.setIcon(icon("stop" if live else "mic", INK))
        self.mic.setProperty("active", live)
        self.mic.style().polish(self.mic)
        if self.draggable:
            self.preview.clear()
            action = "Завершить диктовку" if live else "Диктовать сюда"
            self.mic.setAccessibleName(action)
            self.mic.setToolTip(action + "\n" + self._DRAG_TIP)
        else:
            self.mic.setToolTip("Завершить и вставить" if live else "Диктовать сюда")
        self.card.setObjectName("bubble" if live else "")
        self.card.style().polish(self.card)
        self.setFixedSize(346 if live else self._IDLE_WIDTH, 50)
        if self.draggable:
            self._place()
        else:
            region = (QApplication.screenAt(anchor) or QApplication.primaryScreen()).availableGeometry()
            x = min(max(anchor.x() + 8, region.left()), region.right() - self.width())
            y = anchor.y() + 10
            if y + self.height() > region.bottom():
                y = anchor.y() - self.height() - 32
            self.move(x, max(region.top(), y))
        self.show()

    def offer_resume(self, anchor):
        self.show_at(anchor, True)
        self.pause.hide()
        self.mic.setIcon(icon("mic", INK))
        self.mic.setAccessibleName("Продолжить диктовку")
        self.mic.setToolTip("Продолжить диктовку в этом поле")
        self.abort.setToolTip("Завершить паузу и оставить текст")
        self.preview.setText("Пауза · Продолжить диктовку")

    def update_text(self, text):
        self.preview.setText(self.preview.fontMetrics().elidedText(
            text or "Слушаю…", Qt.ElideLeft, self.preview.width()))
