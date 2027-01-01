"""A floating, non-activating keyboard for desktop dictation."""

from pathlib import Path
from time import monotonic

from PySide6.QtCore import QPointF, QRectF, Qt, QTimer, Signal
from PySide6.QtGui import QColor, QCursor, QFont, QGuiApplication, QPainter, QPainterPath, QPen
from PySide6.QtWidgets import QWidget

from . import APP_NAME
from .swipe import Swipe


_ROWS = {
    "ru": ("ё1234567890-", "йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"),
    "en": ("`1234567890-", "qwertyuiop", "asdfghjkl'", "zxcvbnm"),
}
_SYMBOLS = ("~!@#$%^&*()_", "+=/:;?№€£₽", "[]{}<>«»\"'", "\\|…—–•°")
_MINT, _WHITE, _MUTED = "#61ebc6", "#f1f5fc", "#a7b5c9"
_CENTER = Qt.AlignmentFlag.AlignCenter
# Stroke these small controls directly, independent of OS symbol font coverage.
_ICONS = {
    "shift": [[(-9, 0), (0, -9), (9, 0), (4, 0), (4, 8), (-4, 8), (-4, 0), (-9, 0)]],
    "BackSpace": [[(-10, 0), (-4, -7), (9, -7), (9, 7), (-4, 7), (-10, 0)],
                  [(0, -3), (6, 3)], [(0, 3), (6, -3)]],
    "Left": [[(8, 0), (-8, 0)], [(-2, -6), (-8, 0), (-2, 6)]],
    "Right": [[(-8, 0), (8, 0)], [(2, -6), (8, 0), (2, 6)]],
    "Return": [[(8, -7), (8, 2), (-8, 2)], [(-2, -4), (-8, 2), (-2, 8)]],
    "close": [[(-6, 6), (6, -6)], [(-6, -6), (6, 6)]],
}


class Keyboard(QWidget):
    visibility = Signal(bool)
    typed = Signal(str)
    special = Signal(str)
    dismissed = Signal()

    def __init__(self, predict_dir: Path):
        super().__init__(None, Qt.WindowType.Tool | Qt.WindowType.FramelessWindowHint
                         | Qt.WindowType.WindowStaysOnTopHint
                         | Qt.WindowType.WindowDoesNotAcceptFocus)
        self.setWindowTitle(f"{APP_NAME} · Клавиатура")
        self.setAttribute(Qt.WidgetAttribute.WA_ShowWithoutActivating)
        # On macOS Tool panels normally disappear when the target app activates.
        self.setAttribute(Qt.WidgetAttribute.WA_MacAlwaysShowToolWindow)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
        self.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        self.setMouseTracking(True)

        self._directory = predict_dir
        self._decoders: dict[str, Swipe] = {}
        self._language = "ru"
        self._symbols = False
        self._shift = 0  # off, one letter, caps lock
        self._shift_time = 0.
        self._keys: dict[str, QRectF] = {}
        self._candidates: list[str] = []
        self._trace: list[QPointF] = []
        self._pressed = self._hover = ""
        self._drag = None
        self._swiping = False
        self._message = ""
        self._repeat = QTimer(self)
        self._repeat.timeout.connect(self._repeat_delete)
        self._notice = QTimer(self, singleShot=True)
        self._notice.timeout.connect(self._reset_message)

        screen = QGuiApplication.screenAt(QCursor.pos()) or QGuiApplication.primaryScreen()
        bounds = screen.availableGeometry()
        self.setFixedSize(min(712, bounds.width() - 12), min(316, bounds.height() - 12))
        self.move(bounds.center().x() - self.width() // 2, bounds.bottom() - self.height() - 12)
        self._layout()

    def _layout(self):
        self._keys.clear()
        self._keys["drag"] = QRectF(8, 4, 38, 38)
        self._keys["close"] = QRectF(self.width() - 46, 4, 38, 38)
        width = self.width() - 20
        height = (self.height() - 55) / 5
        rows = _SYMBOLS if self._symbols else _ROWS[self._language]
        self._unit = width / len(rows[1])

        def row(index, items):
            unit = width / sum(weight for _, weight in items)
            x = 10.
            for name, weight in items:
                self._keys[name] = QRectF(x, 45 + index * height, unit * weight, height)
                x += unit * weight

        for index, chars in enumerate(rows[:3]):
            row(index, [(c, 1) for c in chars])
        row(3, [("Tab" if self._symbols else "shift", 1.3)]
            + [(c, 1) for c in rows[3]] + [("BackSpace", 1.3)])
        row(4, [("mode", 1.3), ("lang", 1.1), (",", 1), (" ", 4.1), (".", 1),
                ("Left", 1), ("Right", 1), ("Return", 1.5)])
        self.update()

    def _candidate_rect(self, i):
        width = (self.width() - 100) / 3
        return QRectF(50 + i * width, 5, width, 36)

    def _hit(self, pos):
        for i in range(len(self._candidates)):
            if not self._message and self._candidate_rect(i).contains(pos):
                return f"word{i}"
        for name, rect in self._keys.items():
            if rect.contains(pos):
                return name
        if 0 <= pos.y() < 45 and 0 <= pos.x() < self.width():
            return "drag"
        return ""

    def _cancel_press(self):
        self._repeat.stop()
        self._pressed = ""
        self._drag = None
        self._swiping = False
        self._trace.clear()
        self.update()

    def clear_candidates(self):
        """Call when the target input changes, including during a drag or hold."""
        self._cancel_press()
        self._candidates.clear()
        self._reset_message()

    def showEvent(self, event):
        super().showEvent(event)
        self.visibility.emit(True)

    def hideEvent(self, event):
        self.clear_candidates()
        self.visibility.emit(False)
        super().hideEvent(event)

    def closeEvent(self, event):
        self.dismissed.emit()
        super().closeEvent(event)

    def _notify(self, message):
        self._message = message
        self._notice.start(2400)
        self.update()

    def _reset_message(self):
        self._message = ""
        self.update()

    def _point(self, p):
        return p.x() / self._unit, p.y() / self._unit

    def _recognize(self):
        try:
            if self._language not in self._decoders:
                self._decoders[self._language] = Swipe(self._directory, self._language)
            centers = {ch: self._point(r.center()) for ch, r in self._keys.items() if len(ch) == 1}
            words = self._decoders[self._language].decode(
                [self._point(p) for p in self._trace], centers)
        except (OSError, ValueError):
            self._notify("Не удалось открыть словарь свайпа")
            return
        if not words:
            self._notify("Не удалось распознать жест")
            return
        # Keep only the newest word provisional. No deletion in other programs.
        previous = self._candidates[0] if self._candidates else None
        self._candidates = [self._case(word) for word in words]
        self._use_shift()
        self._reset_message()
        if previous:
            self.typed.emit(previous + " ")

    def _case(self, text):
        return text.upper() if self._shift == 2 else text.capitalize() if self._shift else text

    def _use_shift(self):
        if self._shift == 1:
            self._shift = 0

    def _activate(self, key):
        self._reset_message()
        if key == "close":
            self.close()
        elif key == "lang":
            self._language = "en" if self._language == "ru" else "ru"
            self._symbols = False
            self._layout()
        elif key == "mode":
            self._symbols = not self._symbols
            self._layout()
        elif key == "shift":
            now = monotonic()
            if self._shift == 1 and now - self._shift_time < .45:
                self._shift = 2
            else:
                self._shift = 0 if self._shift else 1
            self._shift_time = now
        elif key.startswith("word"):
            word = self._candidates[int(key[-1])]
            self._candidates.clear()
            self.typed.emit(word + " ")
        elif key in ("Tab", "Left", "Right", "Return"):
            if self._candidates:
                word = self._candidates.pop(0)
                self._candidates.clear()
                self.typed.emit(word)
            self.special.emit(key)
        elif len(key) == 1:
            prefix = ""
            if self._candidates:
                prefix = self._candidates.pop(0) + (" " if key.isalnum() else "")
                self._candidates.clear()
            self.typed.emit(prefix + self._case(key))
            if key.isalpha():
                self._use_shift()

    def _repeat_delete(self):
        if not QGuiApplication.mouseButtons() & Qt.MouseButton.LeftButton:
            self._repeat.stop()
            return
        self._repeat.start(80)
        self.special.emit("BackSpace")

    def mousePressEvent(self, event):
        if event.button() != Qt.MouseButton.LeftButton:
            return
        self._cancel_press()
        p = event.position()
        key = self._pressed = self._hit(p)
        if key == "drag":
            handle = self.windowHandle()
            if not (QGuiApplication.platformName().startswith("wayland") and handle
                    and handle.startSystemMove()):
                self._drag = event.globalPosition().toPoint() - self.pos()
        elif key == "BackSpace":
            if self._candidates:
                self._candidates.clear()
            else:
                self._repeat.start(460)
                self.special.emit("BackSpace")
        elif not self._symbols and len(key) == 1 and key.isalpha():
            self._trace.append(p)
        self.update()

    def _extend(self, pos):
        if self._trace and len(self._trace) < 8192:
            delta = pos - self._trace[0]
            if delta.x()**2 + delta.y()**2 > (.60 * self._unit)**2:
                self._swiping = True
            if (pos - self._trace[-1]).manhattanLength() >= 2:
                self._trace.append(pos)

    def mouseMoveEvent(self, event):
        if self._drag is not None:
            self.move(event.globalPosition().toPoint() - self._drag)
            return
        pos = event.position()
        self._hover = self._hit(pos)
        if self._hover != "BackSpace":
            self._repeat.stop()
        self._extend(pos)
        self.setCursor(Qt.CursorShape.SizeAllCursor if self._hover == "drag"
                       else Qt.CursorShape.PointingHandCursor)
        self.update()

    def leaveEvent(self, event):
        self._hover = ""
        self._repeat.stop()
        self.update()
        super().leaveEvent(event)

    def mouseReleaseEvent(self, event):
        if event.button() != Qt.MouseButton.LeftButton:
            return
        pos = event.position()
        self._extend(pos)
        if self._swiping and self.rect().contains(pos.toPoint()):
            self._recognize()
        elif not self._swiping and self._pressed and self._pressed == self._hit(pos):
            self._activate(self._pressed)
        self._cancel_press()

    def _text(self, painter, rect, text, color, size, bold=False):
        font = self.font()
        font.setPixelSize(size)
        font.setWeight(QFont.Weight.DemiBold if bold else QFont.Weight.Normal)
        painter.setFont(font)
        painter.setPen(QColor(color))
        text = painter.fontMetrics().elidedText(text, Qt.TextElideMode.ElideRight, int(rect.width() - 6))
        painter.drawText(rect, _CENTER, text)

    @staticmethod
    def _box(painter, rect, color, radius=9):
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(color))
        painter.drawRoundedRect(rect, radius, radius)

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setPen(QPen(QColor("#344155"), 1))
        p.setBrush(QColor("#161d2b"))
        p.drawRoundedRect(QRectF(self.rect()).adjusted(.5, .5, -.5, -.5), 17, 17)
        p.setPen(QPen(QColor(_MUTED), 3, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        for x in (24, 30):
            for y in (17, 23, 29):
                p.drawPoint(x, y)

        if self._message or not self._candidates:
            hint = self._message or ("Символы" if self._symbols else
                                     "Проведите по буквам и подтвердите слово пробелом")
            self._text(p, QRectF(50, 4, self.width() - 100, 38), hint, _MUTED, 14)
        else:
            for i, word in enumerate(self._candidates):
                r = self._candidate_rect(i).adjusted(3, 1, -3, -1)
                if self._hover == f"word{i}" or self._pressed == f"word{i}":
                    self._box(p, r, "#344457")
                elif i == 0:
                    self._box(p, r, "#203e42")
                self._text(p, r, word, _WHITE if i else _MINT, 16, i == 0)

        labels = {"mode": ("АБВ" if self._language == "ru" else "ABC") if self._symbols else "?123",
                  "lang": "EN" if self._language == "ru" else "RU", "Tab": "Tab",
                  " ": "Пробел" if self._language == "ru" else "Space"}
        for key, rect in self._keys.items():
            if key == "drag":
                continue
            r = rect.adjusted(2.5, 2.5, -2.5, -2.5)
            letter = len(key) == 1 and key != " "
            active = (key == self._pressed and not self._swiping) or (key == "shift" and self._shift)
            color = _WHITE if letter else _MUTED
            fill = "#303c50" if letter else "#232e40"
            if active or key == "Return":
                fill, color = _MINT, "#10242a"
            elif key == self._hover:
                fill, color = "#42526b", _WHITE
            if key != "close" or key == self._hover or active:
                self._box(p, r, fill)
            if key in _ICONS:
                path = QPainterPath()
                for line in _ICONS[key]:
                    path.moveTo(*line[0])
                    for point in line[1:]:
                        path.lineTo(*point)
                path.translate(r.center())
                p.setPen(QPen(QColor(color), 1.8, Qt.PenStyle.SolidLine,
                              Qt.PenCapStyle.RoundCap, Qt.PenJoinStyle.RoundJoin))
                p.setBrush(Qt.BrushStyle.NoBrush)
                p.drawPath(path)
            else:
                label = labels.get(key, self._case(key))
                self._text(p, r, label, color, 15 if len(label) > 1 else 19, key in ("mode", "lang"))
            if key == "shift" and self._shift == 2:
                self._box(p, QRectF(r.right() - 13, r.top() + 7, 6, 6), color, 3)

        if self._swiping:
            path = QPainterPath(self._trace[0])
            for point in self._trace[1:]:
                path.lineTo(point)
            p.setBrush(Qt.BrushStyle.NoBrush)
            for color, width in (("#4856dfbf", 10), (_MINT, 3.5)):
                p.setPen(QPen(QColor(color), width, Qt.PenStyle.SolidLine,
                              Qt.PenCapStyle.RoundCap, Qt.PenJoinStyle.RoundJoin))
                p.drawPath(path)
            p.setBrush(QColor(_MINT))
            p.drawEllipse(self._trace[-1], 5, 5)
        p.end()
