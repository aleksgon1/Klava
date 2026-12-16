"""Widgets for the main editor and the non-activating, floating mic."""
import sys
from collections import deque

from PySide6.QtCore import QPoint, QRectF, QSize, QTimer, Qt, Signal
from PySide6.QtGui import (QColor, QIcon, QKeySequence, QPainter,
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
        on = self.isChecked()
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
        self.setWindowIcon(QIcon(render(LOGO, 128)))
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
        controls.addWidget(self.shortcut)
        controls.addWidget(self.abort)
        root.addLayout(controls)
        modes = row(spacing=22)
        self.mic = self.option(modes, "cursor", "Микрофон у курсора",
                               "Показать микрофон после щелчка в текстовом поле")
        self.keys = self.option(modes, "keys", "Экранная клавиатура",
                                "Открыть плавающую клавиатуру со свайпом")
        root.addLayout(modes)
        cleanup = row()
        self.fillers = self.option(cleanup, "filter", "Убирать слова-паразиты",
                                   "Применять к русской речи только после завершения диктовки")
        root.addLayout(cleanup)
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
        self.editor.setReadOnly(active)
        self.editor.setPlaceholderText("Слушаю…" if active else "Нажмите «Начать» и говорите…")
        self.meter.buffer.clear()
        self.meter.update()
        self.count()

    def closeEvent(self, event):
        event.ignore()
        self.closing.emit()


class Bubble(QWidget):
    """Idle mic next to a caret or a compact, live transcript during dictation."""
    def __init__(self):
        super().__init__(None, Qt.Tool | Qt.FramelessWindowHint |
                         Qt.WindowStaysOnTopHint | Qt.WindowDoesNotAcceptFocus)
        self.setAttribute(Qt.WA_ShowWithoutActivating)
        if sys.platform == "darwin":
            self.setAttribute(Qt.WA_MacAlwaysShowToolWindow)
        self.setAttribute(Qt.WA_TranslucentBackground)
        self.setFocusPolicy(Qt.NoFocus)
        self.point = QPoint()
        self.live = False
        frame = row(self)
        self.card = QFrame()
        frame.addWidget(self.card)
        bar = row(self.card, 3, 6)
        self.mic = button("mic", "Диктовать сюда", color=INK)
        self.mic.setObjectName("float")
        self.mic.setFixedSize(42, 42)
        self.mic.setIconSize(QSize(23, 23))
        self.preview = label("")
        self.preview.setFixedWidth(236)
        self.abort = button("close", "Отменить")
        for w in (self.mic, self.abort):
            w.setFocusPolicy(Qt.NoFocus)
        bar.addWidget(self.mic)
        bar.addWidget(self.preview)
        bar.addWidget(self.abort)

    def show_at(self, anchor, live=False):
        self.live, self.point = live, anchor
        self.preview.setVisible(live)
        self.abort.setVisible(live)
        self.mic.setEnabled(True)
        self.mic.setIcon(icon("stop" if live else "mic", INK))
        self.mic.setProperty("active", live)
        self.mic.style().polish(self.mic)
        self.mic.setToolTip("Завершить и вставить" if live else "Диктовать сюда")
        self.card.setObjectName("bubble" if live else "")
        self.card.style().polish(self.card)
        self.setFixedSize(346 if live else 48, 50)
        region = (QApplication.screenAt(anchor) or QApplication.primaryScreen()).availableGeometry()
        x = min(max(anchor.x() + 8, region.left()), region.right() - self.width())
        y = anchor.y() + 10
        if y + self.height() > region.bottom():
            y = anchor.y() - self.height() - 32
        self.move(x, max(region.top(), y))
        self.show()

    def update_text(self, text):
        self.preview.setText(self.preview.fontMetrics().elidedText(
            text or "Слушаю…", Qt.ElideLeft, self.preview.width()))
