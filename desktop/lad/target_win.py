"""Windows UI Automation for focus and SendInput for Unicode typing."""
from __future__ import annotations

import ctypes as C
import os
import sys
from ctypes import wintypes as W
from time import monotonic, sleep

from comtypes import COMError

from .targets import Backend, Target, logical

_KEYS = {"BackSpace": 8, "Return": 13, "Left": 37, "Right": 39, "Tab": 9}
_UP, _UNICODE = 2, 4
_START, _END, _CHARACTER = 0, 1, 0  # UIA TextPatternRangeEndpoint, TextUnit
_MOVED = "Курсор или текст изменился. Диктовка остановлена."


class AppendLive:
    """Stream new RNN-T tokens in controls without a verifiable text range.

    Never send Backspace, Ctrl+Z or a repeated prefix to such a control.
    """
    editable = False

    def __init__(self, backend, target):
        self.backend, self.target = backend, target
        self.text = ""

    def update(self, text):
        if not text.startswith(self.text):
            raise RuntimeError("Нельзя безопасно исправить уже введённые слова.")
        if text != self.text:
            self.backend.type_text(self.target, text[len(self.text):])
            self.text = text

    def cancel(self):
        if self.text:
            raise RuntimeError("Запись остановлена. Введённые слова остались в поле.")


def _selection(pattern):
    ranges = pattern.GetSelection()
    if not ranges or ranges.Length != 1:
        raise RuntimeError(_MOVED)
    return ranges.GetElement(0)


def _units(text):
    return len(text.encode("utf-16-le")) // 2


def _at_chat_end(caret, document):
    # Chromium can place the caret just beyond DocumentRange.End, or before
    # the single virtual newline after a placeholder in an empty paragraph.
    if caret.CompareEndpoints(_START, document, _END) >= 0:
        return True
    tail = caret.Clone()
    tail.MoveEndpointByRange(_END, document, _END)
    return tail.GetText(3) in ("", "\n", "\r", "\r\n")


def _chat_offset(caret, document):
    """Measure the insertion position without reading the user's draft."""
    if caret.CompareEndpoints(_START, document, _START) == 0:
        return 0
    # UIA can step out of the textbox, so the reported movement alone cannot
    # give us the distance to its start. Bound the search for long documents.
    low, high, count = 1, 4096, 16
    while low <= high:
        probe = caret.Clone()
        moved = -probe.MoveEndpointByUnit(_START, _CHARACTER, -count)
        side = probe.CompareEndpoints(_START, document, _START)
        if side == 0:
            return moved
        if side < 0:
            high = count - 1
        else:
            if moved < count:
                break
            low = count + 1
        count = min(2 * count, (low + high) // 2)
    return None


def _matches_offset(span, document, offset):
    probe = span.Clone()
    if offset and probe.MoveEndpointByUnit(_START, _CHARACTER, -offset) != -offset:
        return False
    return probe.CompareEndpoints(_START, document, _START) == 0


def _chat_span(caret, document, text, offset, at_end):
    # A contenteditable redraw can detach even a cloned UIA endpoint. Rebuild
    # the range from the *current* caret in the same field, without selecting
    # anything. A match elsewhere in the document is never sufficient.
    if at_end and not _at_chat_end(caret, document):
        return None
    units = _units(text)
    for count in dict.fromkeys((len(text), units)):
        span = caret.Clone()
        moved = span.MoveEndpointByUnit(_START, _CHARACTER, -count)
        if (moved == -count and _matches_offset(span, document, offset)
                and span.GetText(units + 1) == text):
            return span
    return None


class WindowsLive(AppendLive):
    """Bind a dictation to the caret and the characters this session supplied."""
    editable = True

    def __init__(self, backend, target, origin):
        super().__init__(backend, target)
        self.origin = origin
        self.sent_at = 0.0
        self.chat_end = False
        self.chat_offset = None
        self.placeholder = False

    def _span(self):
        pattern = self.backend.live_pattern(self.target)
        caret = _selection(pattern)
        if caret.CompareEndpoints(_START, caret, _END) != 0:
            # An earlier queued replacement can still own the selection.
            return None
        if self.text and self.chat_offset is not None:
            document = pattern.DocumentRange
            span = _chat_span(caret, document, self.text, self.chat_offset, self.chat_end)
            if span is None and self.placeholder:
                # The only permitted shift is removal of the whole hint.
                span = _chat_span(caret, document, self.text, 0, True)
                if span is not None:
                    self.chat_offset = 0
            if span is not None:
                self.placeholder = False
            return span
        span = caret.Clone()
        if self.text:
            # Edit and RichEdit disagree on how many UIA characters an emoji
            # contains. The original endpoint avoids counting backwards.
            if caret.CompareEndpoints(_START, self.origin, _START) <= 0:
                return None
            span.MoveEndpointByRange(_START, self.origin, _START)
        elif span.CompareEndpoints(_START, self.origin, _START) != 0:
            return None
        elif getattr(self.target.element, "CurrentFrameworkId", "") == "Chrome":
            document = pattern.DocumentRange
            self.chat_end = _at_chat_end(caret, document)
            self.chat_offset = _chat_offset(caret, document)
            self.placeholder = (self.chat_end and self.chat_offset != 0
                                and caret.CompareEndpoints(_START, document, _END) < 0)
            if self.placeholder and self.chat_offset is None:
                self.chat_offset = 0
        if self.text and span.GetText(_units(self.text) + 1) != self.text:
            return None
        return span

    def _verified(self):
        # SendInput queues events. A last, buffered audio packet can arrive
        # before the target processes the previous few characters.
        deadline = self.sent_at + .060
        if self.chat_offset is not None and self.text:
            # A DOM rebuild can also coincide with a later recognition packet.
            deadline = max(deadline, monotonic() + .060)
        span = self._span()
        while span is None and monotonic() < deadline:
            sleep(.005)
            span = self._span()
        if span is None:
            raise RuntimeError(_MOVED)
        return span

    def can_resume(self):
        """Check the original field and range without selecting or typing."""
        if not self.text or not self.backend.same_target(self.target):
            return False
        try:
            return self._span() is not None
        except Exception:
            # A UIA range can expire while the app is in the background.
            return False

    def update(self, text):
        if text == self.text:
            return
        try:
            span = self._verified()
            if text.startswith(self.text):
                self.backend.type_text(self.target, text[len(self.text):])
            else:
                self._revise(span, text)
            self.sent_at = monotonic()
            self.text = text
        except RuntimeError:
            raise
        except Exception:
            raise RuntimeError("Не удалось подтвердить позицию ввода.") from None

    def _revise(self, span, text):
        # Select only the changed suffix, including for final filler cleanup.
        # Never send deletion events for a guessed number of characters.
        common = os.path.commonprefix((self.text, text))
        if common:
            suffix = span.Clone()
            expected = self.text[len(common):]
            moved = suffix.MoveEndpointByUnit(_START, _CHARACTER, len(common))
            if moved == len(common) and suffix.GetText(_units(expected) + 1) == expected:
                span = suffix
            else:
                # Combining marks and emoji can count as one or several UIA
                # units. Use the full verified range instead of guessing.
                common = ""
        old = self.text[len(common):]
        if not old or self.backend.modifiers_down():
            raise RuntimeError("Не удалось подтвердить замену текста.")
        self.backend._check(self.target)
        span.Select()
        # Chromium can still report the old collapsed caret just after Select.
        # Poll the selection only. Never repeat Select or type on a mismatch.
        deadline = monotonic() + .060
        while True:
            selected = _selection(self.backend.live_pattern(self.target))
            if (selected.CompareEndpoints(_START, selected, _END) != 0 or
                    selected.CompareEndpoints(_END, span, _END) != 0 or
                    monotonic() >= deadline):
                break
            sleep(.005)
        if (selected.CompareEndpoints(_START, span, _START) != 0 or
                selected.CompareEndpoints(_END, span, _END) != 0 or
                selected.GetText(_units(old) + 1) != old):
            raise RuntimeError(_MOVED)
        if text == common:
            self.backend.press(self.target, "BackSpace")
        else:
            self.backend.type_text(self.target, text[len(common):])

    def cancel(self):
        self.update("")


class _Keyboard(C.Structure):
    _fields_ = [("vk", W.WORD), ("scan", W.WORD), ("flags", W.DWORD),
                ("time", W.DWORD), ("extra", C.c_size_t)]


class _Mouse(C.Structure):
    _fields_ = [("dx", W.LONG), ("dy", W.LONG), ("data", W.DWORD),
                ("flags", W.DWORD), ("time", W.DWORD), ("extra", C.c_size_t)]


class _Union(C.Union):
    _fields_ = [("keyboard", _Keyboard), ("mouse", _Mouse)]


class _Input(C.Structure):
    _fields_ = [("type", W.DWORD), ("payload", _Union)]


def _events(text: str, key: str | None):
    # Send both halves of surrogate pairs as UTF-16 units, preserving their order.
    data = text.encode("utf-16-le")
    units = [0] if key else memoryview(data).cast("H")
    batch = (_Input * (len(units) * 2))()
    vk = _KEYS[key] if key else 0
    for i, unit in enumerate(units):
        for up in (0, 1):
            event = batch[2 * i + up]
            event.type = 1  # INPUT_KEYBOARD
            event.payload.keyboard = _Keyboard(vk, unit, (0 if key else _UNICODE) | up * _UP)
    return batch


class Windows(Backend):
    available = True
    reason = ""

    def __init__(self):
        import comtypes.client as client

        if getattr(sys, "frozen", False):
            client.gen_dir = None
        self.uia = u = client.GetModule(os.path.join(os.environ["SystemRoot"], "System32", "UIAutomationCore.dll"))
        self.automation = client.CreateObject(u.CUIAutomation8, interface=u.IUIAutomation2)
        self.automation.ConnectionTimeout = 500
        self.automation.TransactionTimeout = 300
        self.user = lib = C.WinDLL("user32", use_last_error=True)
        lib.GetForegroundWindow.restype = W.HWND
        lib.GetWindowThreadProcessId.argtypes = W.HWND, C.POINTER(W.DWORD)
        lib.GetAsyncKeyState.argtypes = [C.c_int]
        lib.GetAsyncKeyState.restype = W.SHORT
        lib.SendInput.argtypes = W.UINT, C.POINTER(_Input), C.c_int
        lib.SendInput.restype = W.UINT

    def _down_key(self, vk):
        return bool(self.user.GetAsyncKeyState(vk) & 0x8000)

    def _mouse_down(self):
        return self._down_key(1)

    def shortcut_down(self):
        return self._down_key(0x11) and self._down_key(0x12) and self._down_key(0x44)

    def edit_down(self):
        return self._down_key(0x11) and self._down_key(0x12) and self._down_key(0x45)

    def selected_passage(self, target):
        """Read only the selection explicitly requested by Ctrl+Alt+E."""
        self._check(target)
        first = _selection(self.live_pattern(target)).Clone()
        text = first.GetText(32001)
        if not text.strip() or _units(text) > 32000:
            raise ValueError("Выделите текст длиной до 32 000 символов.")

        def unchanged():
            try:
                self._check(target)
                current = _selection(self.live_pattern(target))
                return (current.CompareEndpoints(_START, first, _START) == 0 and
                        current.CompareEndpoints(_END, first, _END) == 0 and
                        current.GetText(_units(text) + 1) == text)
            except Exception:
                return False

        def apply(value):
            if not unchanged():
                raise RuntimeError("Выделение изменилось.")
            # Unicode input only. Never simulate Enter in a chat.
            self.type_text(target, value.replace("\r\n", "\n").replace("\r", "\n"))

        return text, unchanged, apply

    def modifiers_down(self):
        return any(self._down_key(vk) for vk in (0x10, 0x11, 0x12, 0x5B, 0x5C))

    def _over(self, target):
        rect = target.element.CurrentBoundingRectangle
        point = W.POINT()
        return bool(self.user.GetCursorPos(C.byref(point)) and rect.left <= point.x < rect.right
                    and rect.top <= point.y < rect.bottom)

    def _front(self):
        handle = self.user.GetForegroundWindow()
        pid = W.DWORD()
        if handle:
            self.user.GetWindowThreadProcessId(handle, C.byref(pid))
        return handle, pid.value

    def _writable(self, element):
        u = self.uia
        if (element.CurrentControlType not in (u.UIA_EditControlTypeId, u.UIA_DocumentControlTypeId)
                or not element.CurrentHasKeyboardFocus or not element.CurrentIsEnabled
                or element.CurrentIsPassword or element.CurrentIsOffscreen):
            return False
        value = element.GetCurrentPattern(u.UIA_ValuePatternId)
        if value:
            return not value.QueryInterface(u.IUIAutomationValuePattern).CurrentIsReadOnly
        # A Document may also be a static web page. Accept only an explicit
        # writable attribute. Do not fetch the value or the text of any range.
        pattern = element.GetCurrentPattern(u.UIA_TextPatternId)
        if pattern:
            doc = pattern.QueryInterface(u.IUIAutomationTextPattern).DocumentRange
            return doc.GetAttributeValue(u.UIA_IsReadOnlyAttributeId) is False
        return False

    def _anchor(self, element):
        u = self.uia
        try:
            pattern = element.GetCurrentPattern(u.UIA_TextPattern2Id)
            if pattern:
                active, caret = pattern.QueryInterface(u.IUIAutomationTextPattern2).GetCaretRange()
                if active and caret:
                    rects = caret.GetBoundingRectangles()
                    if rects and len(rects) >= 4 and rects[3] > 0:
                        return logical(round(rects[0]), round(rects[1] + rects[3]))
        except (OSError, ValueError, TypeError, COMError):
            pass
        rect = element.CurrentBoundingRectangle
        point = W.POINT()
        if (self.user.GetCursorPos(C.byref(point)) and rect.left <= point.x < rect.right
                and rect.top <= point.y < rect.bottom):
            return logical(point.x, point.y)
        return logical(rect.left + 8, min(rect.top + 28, rect.bottom))

    def _focused(self):
        handle, pid = self._front()
        if not pid or pid == os.getpid():
            return None
        element = self.automation.GetFocusedElement()
        if not element or element.CurrentProcessId != pid or not self._writable(element):
            return None
        return Target(*self._anchor(element), pid, element, handle)

    def _matching_field(self, target):
        front = target.window, target.pid
        if front != self._front():
            return None
        field = self.automation.GetFocusedElement()
        if (field and field.CurrentProcessId == target.pid
                and bool(self.automation.CompareElements(target.element, field))
                and self._writable(field) and front == self._front()):
            return field
        return None

    def _same(self, target):
        return self._matching_field(target) is not None

    def live_pattern(self, target):
        # Win32 Edit can cache stale characters after an equal-length change.
        # Get a new element and pattern before reading any part of our range.
        field = self._matching_field(target)
        if field is None:
            raise RuntimeError(_MOVED)
        raw = field.GetCurrentPattern(self.uia.UIA_TextPatternId)
        return raw.QueryInterface(self.uia.IUIAutomationTextPattern) if raw else None

    def begin_live(self, target):
        self._check(target)
        try:
            pattern = self.live_pattern(target)
            if pattern:
                caret = _selection(pattern)
                if caret.CompareEndpoints(_START, caret, _END) == 0:
                    return WindowsLive(self, target, caret.Clone())
        except (COMError, OSError, AttributeError, ValueError, TypeError, RuntimeError):
            self._check(target)
        return AppendLive(self, target)

    def _send(self, target, text, key):
        # Limit the time between the last check and injection. SendInput queues
        # each batch atomically, so even long messages expose no clipboard data.
        for start in range(0, max(1, len(text)), 256):
            events = _events(text[start:start + 256], key)
            if start:
                self._check(target)
            if self.modifiers_down():
                raise RuntimeError("Отпустите клавиши Shift, Ctrl, Alt и Win.")
            if self._front() != (target.window, target.pid):
                raise RuntimeError("Активное окно изменилось.")
            if self.user.SendInput(len(events), events, C.sizeof(_Input)) != len(events):
                raise RuntimeError("Windows отклонила ввод в это окно.")
