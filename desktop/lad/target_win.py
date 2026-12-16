"""Windows UI Automation for focus and SendInput for Unicode typing."""
from __future__ import annotations

import ctypes as C
import os
import sys
from ctypes import wintypes as W

from comtypes import COMError

from .targets import Backend, Target, logical

_KEYS = {"BackSpace": 8, "Return": 13, "Left": 37, "Right": 39, "Tab": 9}
_UP, _UNICODE = 2, 4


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

    def _same(self, target):
        front = target.window, target.pid
        if front != self._front():
            return False
        field = self.automation.GetFocusedElement()
        return (bool(field) and field.CurrentProcessId == target.pid
                and bool(self.automation.CompareElements(target.element, field))
                and self._writable(field) and front == self._front())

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
