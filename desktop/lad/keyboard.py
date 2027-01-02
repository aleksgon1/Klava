"""A floating, non-activating keyboard for desktop dictation."""

from pathlib import Path
from time import monotonic

from PySide6.QtCore import QPointF, QRectF, Qt, QTimer, Signal
from PySide6.QtGui import QColor, QCursor, QFont, QGuiApplication, QPainter, QPainterPath, QPen
from PySide6.QtWidgets import QWidget

from . import APP_NAME
from .gesture import Choice, resolve
from .language import tokens
from .layout_switch import BRANDS, alternate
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

    def __init__(self, predict_dir: Path, personal=None):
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
        self.personal = personal
        self.prepare_target = None
        self._tail = self._phrase = self._correcting = ""
        self._word_live = None
        self._rejected = False
        self._expire = QTimer(self, singleShot=True, interval=60_000)
        self._expire.timeout.connect(self.clear_candidates)
        self._decoders: dict[str, Swipe] = {}
        self._language = "ru"
        self._symbols = False
        self._shift = 0  # off, one letter, caps lock
        self._shift_time = 0.
        self._keys: dict[str, QRectF] = {}
        self._candidates: list[str] = []
        self._parts: list[list[str]] = []
        self._part = 0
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
        top = 85 if self._parts else 45
        height = (self.height() - top - 10) / 5
        rows = _SYMBOLS if self._symbols else _ROWS[self._language]
        self._unit = width / len(rows[1])

        def row(index, items):
            unit = width / sum(weight for _, weight in items)
            x = 10.
            for name, weight in items:
                self._keys[name] = QRectF(x, top + index * height, unit * weight, height)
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
        return QRectF(50 + i * width, 45 if self._parts else 5, width, 36)

    def _part_rects(self):
        """The current phrase and both adjacent pages, including on a small screen."""
        if not self._parts:
            return
        available = self.width() - 100
        count = min(len(self._parts), max(1, (available - 76) // 90))
        page = self._part // count * count
        shown = self._parts[page:page+count]
        pad = 38 if count < len(self._parts) else 0
        width = (available - 2*pad) / len(shown)
        if page:
            yield "previous", "‹", QRectF(50, 5, pad, 36)
        if page + count < len(self._parts):
            yield "next", "›", QRectF(self.width()-50-pad, 5, pad, 36)
        for i, options in enumerate(shown):
            yield f"part{page+i}", options[0], QRectF(50+pad+i*width, 5, width, 36)
        yield "accept", "✓", QRectF(self.width()-50, 45, 40, 36)

    def _hit(self, pos):
        if self._parts and not self._message:
            for key, _, rect in self._part_rects():
                if rect.contains(pos):
                    return key
        for i in range(len(self._candidates)):
            if not self._message and self._candidate_rect(i).contains(pos):
                return f"word{i}"
        if self._can_complete() and self._phrase_rect().contains(pos):
            return "phrase"
        for name, rect in self._keys.items():
            if rect.contains(pos):
                if self.personal and self.personal.training and len(name) == 1 and name.isalpha():
                    def distance(letter):
                        target = self._keys[letter]
                        delta = pos - self._center(letter)
                        return (delta.x()/target.width())**2 + (delta.y()/target.height())**2
                    return min((k for k in self._keys if len(k) == 1 and k.isalpha()),
                               key=distance)
                return name
        if 0 <= pos.y() < 45 and 0 <= pos.x() < self.width():
            return "drag"
        return ""

    def _center(self, key):
        rect = self._keys[key]
        if not self.personal:
            return rect.center()
        x, y = self.personal.offset(key)
        return rect.center() + QPointF(x*rect.width(), y*rect.height())

    def _can_complete(self):
        return bool(self._phrase and not self._candidates and not self._message and not self._symbols)

    def _phrase_rect(self):
        return QRectF(50, 4, self.width()-100, 38)

    def _cancel_press(self):
        self._repeat.stop()
        self._pressed = ""
        self._drag = None
        self._swiping = False
        self._trace.clear()
        self.update()

    def clear_candidates(self):
        """Call when the target input changes, including during a drag or hold."""
        self._expire.stop()
        self._word_live = None
        self._tail = self._phrase = self._correcting = ""
        self._cancel_press()
        self._discard_gesture()
        self._reset_message()

    def _pending_gesture(self):
        if self._parts:
            return " ".join(options[0] for options in self._parts)
        return self._candidates[0] if self._candidates else ""

    def before_dictation(self):
        if self._parts:
            self._expire.start()
            self._notify("Подтвердите фразу пробелом или ✓")
            return False
        return True

    def _discard_gesture(self):
        self._candidates = []
        if self._parts:
            self._parts = []
            self._part = 0
            self._layout()

    def reject_input(self):
        """Synchronous controller feedback. Do not learn from a rejected insertion."""
        self._rejected = True
        self.clear_candidates()

    def local_context(self, text):
        if text != self._tail:
            self.clear_candidates()
            self._tail = text
            self._expire.start()
            self._suggest()
            self.update()

    @property
    def has_context(self):
        return bool(self._tail or self._candidates or self._correcting)

    @property
    def correcting(self):
        return bool(self._correcting)

    def _decoder(self, language=None):
        language = language or self._language
        if language not in self._decoders:
            self._decoders[language] = Swipe(self._directory, language)
        return self._decoders[language]

    def _vocabulary(self):
        return self.personal.words_for_swipe() if self.personal else {}

    def _suggest(self):
        self._phrase = ""
        if self._symbols or not self._tail.endswith(" ") or not tokens(self._tail):
            return
        try:
            model = self._decoder().model
            if model:
                local = self._vocabulary()
                self._phrase = model.continuation(self._tail, lambda word: local.get(word, ("", 0.))[1])
        except (ValueError, OSError):
            pass

    def _send(self, text):
        self._rejected = False
        self.typed.emit(text)
        if self._rejected:
            return False
        # Only text submitted by this keyboard. Never read an external field.
        for ch in text:
            if not ch.isalpha() and ch not in "'-":
                word = self._tail.rsplit(" ", 1)[-1]
                if ch in " ,.?!;:" and word.isalpha() and self.personal:
                    if self._correcting:
                        self.personal.observe(self._correcting, word)
                    self.personal.learn(word)
                self._correcting = ""
            self._tail = (self._tail + ch)[-256:]
        self._expire.start()
        if not self._candidates:
            self._suggest()
        return True

    def _erase(self):
        self._rejected = False
        self._word_live = None
        self.special.emit("BackSpace")
        if self._rejected:
            return
        if self._tail and self.personal and self.personal.training:
            word = self._tail.rsplit(" ", 1)[-1]
            if word.isalpha() and not self._correcting:
                self._correcting = word
            elif not word:
                self._correcting = ""
        self._tail = self._tail[:-1]
        self._phrase = ""
        self._expire.start()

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

    def _segments(self):
        """Split one stroke at deliberate visits to the inner part of Space."""
        space = self._keys[" "]
        inner = space.adjusted(0, .15*space.height(), 0, 0)
        chunks = []
        current = []
        for point in self._trace:
            if inner.contains(point):
                if current:
                    chunks.append(current)
                    current = []
            else:
                current.append(point)
        trailing = not current
        if current:
            chunks.append(current)
        if len(chunks) > 12:
            raise ValueError("Too many gesture segments")

        def trim(points):
            # Remove the connecting line from Space up to the first clear turn.
            # Sparse paths (e.g. a stylus) already start on the intended letter.
            if len(points) < 4 or (points[1]-points[0]).manhattanLength() > .75*self._unit:
                return points
            start = points[0]
            for j in range(1, len(points)-1):
                delta = points[j]-start
                if delta.manhattanLength() < .35*self._unit:
                    continue
                end = j+1
                while end < len(points)-1 and (points[end]-points[j]).manhattanLength() < .32*self._unit:
                    end += 1
                step = points[end]-points[j]
                if (step.y() >= 0 or
                        abs(delta.x()*step.y()-delta.y()*step.x()) >
                        .72 * QPointF.dotProduct(delta, step)):
                    return points[j:]
            return points[-1:]

        for i, chunk in enumerate(chunks):
            if i:
                chunk = trim(chunk)
            if i < len(chunks)-1 or trailing:
                chunk = trim(chunk[::-1])[::-1]
            chunks[i] = chunk
        return chunks, trailing

    def _stroke_scores(self, chunk, centers, model, local):
        key = self._hit(chunk[0])
        if len(chunk) == 1 or (len(key) == 1 and key.isalpha() and
                               all(self._keys[key].contains(p) for p in chunk)):
            return [Choice(key, 0.)] if len(key) == 1 and key.isalpha() else []
        points = [self._point(p) for p in chunk]
        primary = model.ranked(points, centers, personal=local)
        deviation = primary[0].deviation if primary else float("inf")
        if deviation >= .28:
            # Decode the *same physical keys* in the other alphabet. Missing
            # keys cannot be touched, so discard words that need any of them.
            other = self._decoder("en" if self._language == "ru" else "ru")
            positions = {alternate(ch): xy for ch, xy in centers.items()}
            if "е" in positions:
                positions.setdefault("ё", positions["е"])
            mapped = {c: positions.get(c, (-10., -10.)) for c in other.alphabet}
            for option in other.ranked(points, mapped, personal=local, limit=4):
                if (len(option.word) >= 4 and option.deviation < .25 and
                        option.deviation + .20 < deviation and
                        all(c in positions for c in option.word.lower() if c.isalpha())):
                    primary.append(option._replace(score=option.score - 1.5))
                    break
        return primary

    def _recognize(self):
        previous = self._pending_gesture()
        local = {key: (word, .35) for key, word in BRANDS.items()}
        local.update(self._vocabulary())
        try:
            chunks, trailing = self._segments()
        except ValueError:
            self._notify("Разделите длинную фразу на несколько жестов")
            return
        try:
            model = self._decoder()
            centers = {ch: self._point(self._center(ch)) for ch in self._keys if len(ch) == 1}
            rows = [self._stroke_scores(chunk, centers, model, local) for chunk in chunks]
            choices = resolve(rows, self._tail + previous, model.model)
            if not choices:
                self._notify("Не удалось распознать жест")
                return
            for i, words in enumerate(choices):
                if self.personal:
                    fixed = self.personal.apply(words[0])
                    if fixed != words[0]:
                        words = list(dict.fromkeys([fixed] + words))[:3]
                if i == 0 or self._shift == 2:
                    words = [self._case(word) for word in words]
                choices[i] = list(dict.fromkeys(words))
        except (OSError, ValueError):
            self._notify("Не удалось открыть словарь свайпа")
            return
        # A multiword swipe stays editable until Space, punctuation, a new
        # stroke, or explicit confirmation. Never delete text in another app.
        self._discard_gesture()
        accepted = [previous] if previous else []
        if trailing:
            accepted.extend(options[0] for options in choices)
        elif len(choices) > 1:
            self._parts = choices
            self._part = len(choices)-1
            self._candidates = choices[-1]
            self._layout()
        else:
            self._candidates = choices[0]
        self._use_shift()
        self._reset_message()
        self._expire.start()
        if accepted:
            self._send(" ".join(accepted) + " ")

    def _case(self, text):
        return text.upper() if self._shift == 2 else text[:1].upper()+text[1:] if self._shift else text

    def external_key(self, backend, field, text):
        """Hold only virtual keystrokes in a verified editable UIA range.

        WindowsLive checks the original caret and owned text before each
        update, including the final replacement. Never retry a failed write.
        """
        live, self._word_live = self._word_live, None
        if (not self.personal or not self.personal.prefixes or self._correcting
                or len(text) != 1):
            return False
        if live is not None and live.target is not field:
            return False
        if live is not None and text in " .,!?;:":
            old = live.text
            fixed = self.personal.apply(old)
            if old != fixed and self._tail.endswith(old):
                live.update(fixed + text)
                self._tail = self._tail[:-len(old)] + fixed
                return True
            return False
        prefix = (live.text if live else "") + text
        if prefix.lower() not in self.personal.prefixes:
            return False
        if live is None:
            if self._tail and not self._tail[-1].isspace():
                return False
            try:
                live = backend.begin_live(field)
                if not live or not live.editable:
                    return False
                # Check at most one adjacent character on each side. Skip a
                # caret inside a word, address or identifier.
                for endpoint, step in ((0, -1), (1, 1)):
                    neighbor = live.origin.Clone()
                    if (neighbor.MoveEndpointByUnit(endpoint, 0, step)
                            and not neighbor.GetText(1).isspace()):
                        return False
            except Exception:
                # Only a read has been attempted. Direct typing remains available.
                return False
        live.update(prefix)
        self._word_live = live
        return True

    def _use_shift(self):
        if self._shift == 1:
            self._shift = 0

    def _activate(self, key):
        self._reset_message()
        if key == "close":
            self.close()
        elif key == "lang":
            if self._parts and not self._send(self._pending_gesture() + " "):
                return
            self.clear_candidates()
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
        elif self._parts and (key.startswith("part") or key in ("previous", "next")):
            if key.startswith("part"):
                self._part = int(key[4:])
            else:
                visible = [int(k[4:]) for k, _, _ in self._part_rects() if k.startswith("part")]
                self._part = visible[0]-1 if key == "previous" else visible[-1]+1
            self._candidates = self._parts[self._part]
            self._expire.start()
        elif key == "accept" and self._parts:
            phrase = self._pending_gesture()
            self._discard_gesture()
            self._send(phrase + " ")
        elif key.startswith("word"):
            word = self._candidates[int(key[-1])]
            if self._parts:
                self._candidates.remove(word)
                self._candidates.insert(0, word)
                self._expire.start()
            else:
                self._discard_gesture()
                self._send(word + " ")
        elif key == "phrase" and self._can_complete():
            self._send(self._phrase + " ")
        elif key in ("Tab", "Left", "Right", "Return"):
            if self._candidates:
                word = self._pending_gesture()
                self._discard_gesture()
                if not self._send(word):
                    return
            self.special.emit(key)
            self.clear_candidates()
        elif len(key) == 1:
            prefix = ""
            if self._candidates:
                prefix = self._pending_gesture() + (" " if key.isalnum() else "")
                self._discard_gesture()
            self._send(prefix + self._case(key))
            if key.isalpha():
                self._use_shift()

    def _repeat_delete(self):
        if not QGuiApplication.mouseButtons() & Qt.MouseButton.LeftButton:
            self._repeat.stop()
            return
        self._repeat.start(80)
        self._erase()

    def mousePressEvent(self, event):
        if event.button() != Qt.MouseButton.LeftButton:
            return
        self._cancel_press()
        if self.prepare_target:
            self.prepare_target()
        p = event.position()
        key = self._pressed = self._hit(p)
        if key == "drag":
            handle = self.windowHandle()
            if not (QGuiApplication.platformName().startswith("wayland") and handle
                    and handle.startSystemMove()):
                self._drag = event.globalPosition().toPoint() - self.pos()
        elif key == "BackSpace":
            if self._candidates:
                if self._parts:
                    self._parts.pop()
                    self._candidates = self._parts[-1] if self._parts else []
                    self._part = max(0, len(self._parts)-1)
                    if not self._parts:
                        self._layout()
                else:
                    self._discard_gesture()
            else:
                self._repeat.start(460)
                self._erase()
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
        elif (self._pressed == " " and self._can_complete()
              and pos.y() < self._keys[" "].top() - self._unit*.35 and self.rect().contains(pos.toPoint())):
            self._activate("phrase")
        elif not self._swiping and self._pressed and self._pressed == self._hit(pos):
            key = self._pressed
            self._activate(key)
            if len(key) == 1 and key.isalpha() and self.personal and not self._rejected:
                rect = self._keys[key]
                delta = pos - rect.center()
                self.personal.touch(key, delta.x()/rect.width(), delta.y()/rect.height())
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

        if self._can_complete():
            r = self._phrase_rect().adjusted(2, 1, -2, -1)
            self._box(p, r, "#344457" if self._hover == "phrase" else "#232e40")
            self._text(p, r, self._phrase + "     ↑", _MUTED, 16)
        elif self._message or not self._candidates:
            hint = self._message or ("Символы" if self._symbols else
                                     "Свайп через пробел для фразы  ·  Вверх с пробела для подсказки")
            self._text(p, QRectF(50, 4, self.width() - 100, 38), hint, _MUTED, 14)
        else:
            for key, word, rect in self._part_rects():
                r = rect.adjusted(3, 1, -3, -1)
                selected = key in (f"part{self._part}", "accept")
                self._box(p, r, "#344457" if self._hover == key else "#203e42" if selected else "#232e40")
                self._text(p, r, word, _MINT if selected else _WHITE, 16, selected)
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
