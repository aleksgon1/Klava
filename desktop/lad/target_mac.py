"""AX for accessible macOS editors. Quartz events are scoped to the target PID."""
from __future__ import annotations

import os

import ApplicationServices as ax
import Quartz as q
from AppKit import NSWorkspace
from CoreFoundation import CFEqual

from .targets import Backend, Target

_KEYS = {"BackSpace": 51, "Return": 36, "Left": 123, "Right": 124, "Tab": 48}
_SESSION = q.kCGEventSourceStateCombinedSessionState


def _attr(element, key):
    status, result = ax.AXUIElementCopyAttributeValue(element, key, None)
    return result if not status else None


def _can_set(element, name):
    status, ok = ax.AXUIElementIsAttributeSettable(element, name, None)
    return not status and ok


def _pid():
    app = NSWorkspace.sharedWorkspace().frontmostApplication()
    return app.processIdentifier() if app else 0


def _anchor(field):
    selection = _attr(field, "AXSelectedTextRange")
    if selection is not None:
        status, bounds = ax.AXUIElementCopyParameterizedAttributeValue(
            field, "AXBoundsForRange", selection, None)
        if not status and bounds is not None:
            ok, rect = ax.AXValueGetValue(bounds, ax.kAXValueTypeCGRect, None)
            if ok and rect.size.height > 0:
                return round(rect.origin.x), round(rect.origin.y + rect.size.height)
    pos = _attr(field, "AXPosition")
    if pos is not None:
        ok, point = ax.AXValueGetValue(pos, ax.kAXValueTypeCGPoint, None)
        if ok:
            return round(point.x + 8), round(point.y + 24)
    return None


class Mac(Backend):
    def __init__(self):
        self.available = bool(ax.AXIsProcessTrusted())
        self.reason = "" if self.available else (
            "Разрешите Клавдии управление в «Конфиденциальность и безопасность» → "
            "«Универсальный доступ» и перезапустите приложение.")
        self.system = ax.AXUIElementCreateSystemWide()
        ax.AXUIElementSetMessagingTimeout(self.system, 0.3)

    def _mouse_down(self):
        return bool(q.CGEventSourceButtonState(_SESSION, q.kCGMouseButtonLeft))

    def shortcut_down(self):
        modifiers = q.kCGEventFlagMaskControl | q.kCGEventFlagMaskAlternate
        return (self.available and q.CGEventSourceFlagsState(_SESSION) & modifiers == modifiers
                and bool(q.CGEventSourceKeyState(_SESSION, 2)))  # physical D

    def modifiers_down(self):
        flags = q.kCGEventFlagMaskControl | q.kCGEventFlagMaskAlternate
        return bool(q.CGEventSourceFlagsState(_SESSION) & flags)

    def _over(self, target):
        pos = _attr(target.element, "AXPosition")
        size = _attr(target.element, "AXSize")
        if pos is None or size is None:
            return False
        ok, p = ax.AXValueGetValue(pos, ax.kAXValueTypeCGPoint, None)
        valid, s = ax.AXValueGetValue(size, ax.kAXValueTypeCGSize, None)
        cursor = q.CGEventGetLocation(q.CGEventCreate(None))
        return (ok and valid and p.x <= cursor.x < p.x + s.width
                and p.y <= cursor.y < p.y + s.height)

    def _focused(self):
        pid = _pid()
        if not pid or pid == os.getpid():
            return None
        field = _attr(self.system, "AXFocusedUIElement")
        if field is None or ax.AXUIElementGetPid(field, None) != (0, pid):
            return None
        if (_attr(field, "AXRole") not in ("AXTextField", "AXTextArea", "AXComboBox")
                or _attr(field, "AXSubrole") == "AXSecureTextField"
                or _attr(field, "AXProtectedContent") or not _attr(field, "AXEnabled")
                or not _attr(field, "AXFocused")):
            return None
        if not (_can_set(field, "AXSelectedText") or _can_set(field, "AXValue")):
            return None
        anchor = _anchor(field)
        if anchor:
            return Target(*anchor, pid, field)
        return None

    def _equal(self, a, b):
        return bool(CFEqual(a, b))

    def _send(self, target, text, key):
        if text and _can_set(target.element, "AXSelectedText"):
            # Replaces the current selection at the caret in a single AX request.
            if ax.AXUIElementSetAttributeValue(target.element, "AXSelectedText", text):
                raise RuntimeError("Поле отклонило вставку.")
            return
        # Limit to 16 UTF-16 units per event while preserving surrogate pairs.
        chunks = [text[i:i + 8] for i in range(0, len(text), 8)] if text else [""]
        for i, chunk in enumerate(chunks):
            if i:
                self._check(target)
            if _pid() != target.pid:
                raise RuntimeError("Активное окно изменилось.")
            for down in (True, False):
                event = q.CGEventCreateKeyboardEvent(None, _KEYS.get(key, 0), down)
                q.CGEventSetFlags(event, 0)
                if chunk:
                    q.CGEventKeyboardSetUnicodeString(event, len(chunk.encode("utf-16-le")) // 2, chunk)
                q.CGEventPostToPid(target.pid, event)
