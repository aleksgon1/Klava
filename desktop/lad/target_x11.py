"""AT-SPI field identity and insertion, X11 button and shortcut state."""
from __future__ import annotations

import ctypes as c
import os
import shutil
import subprocess
import time
from contextlib import contextmanager

from .targets import Backend, Target, logical

P, I, U, W = c.c_void_p, c.c_int, c.c_uint, c.c_ulong
_EDITABLE, _ENABLED, _FOCUSED, _SHOWING, _READ_ONLY = 7, 8, 12, 25, 43
_TEXT_ROLES = (61, 73, 77, 79, 94)  # Text, Paragraph, EditBar, Entry, DocumentText. No PasswordText.


class _Rect(c.Structure):
    _fields_ = [("x", I), ("y", I), ("w", I), ("h", I)]


def _bind(lib, name, result, *args):
    fn = getattr(lib, name)
    fn.restype, fn.argtypes = result, args
    return fn


class _Field:
    """Keep a reference to the actual accessible, even if the UI tree changes."""
    def __init__(self, api, element):
        self.free = api.g_object_unref
        self.ptr = api.g_object_ref(element)

    def __del__(self):
        if getattr(self, "ptr", None):
            self.free(self.ptr)


class X11(Backend):
    available = True
    reason = ""

    def __init__(self):
        self.tool = shutil.which("xdotool")
        if not self.tool:
            raise RuntimeError("xdotool")
        x = self.x = c.CDLL("libX11.so.6")
        _bind(x, "XOpenDisplay", P, P)
        _bind(x, "XDefaultRootWindow", W, P)
        _bind(x, "XQueryPointer", I, P, W, P, P, P, P, P, P, P)
        _bind(x, "XQueryKeymap", I, P, P)
        _bind(x, "XKeysymToKeycode", c.c_ubyte, P, W)
        self.display = x.XOpenDisplay(None)
        if not self.display:
            raise RuntimeError("X11")
        self.root = x.XDefaultRootWindow(self.display)
        self.d_key = x.XKeysymToKeycode(self.display, ord("d"))
        s = self.spi = c.CDLL("libatspi.so.0")
        _bind(s, "atspi_init", I)
        _bind(s, "atspi_set_timeout", None, I, I)
        _bind(s, "g_object_ref", P, P)
        _bind(s, "g_object_unref", None, P)
        _bind(s, "g_free", None, P)
        _bind(s, "atspi_get_desktop", P, I)
        _bind(s, "atspi_accessible_clear_cache", None, P)
        _bind(s, "atspi_accessible_get_process_id", U, P, P)
        _bind(s, "atspi_accessible_get_child_count", I, P, P)
        _bind(s, "atspi_accessible_get_child_at_index", P, P, I, P)
        _bind(s, "atspi_accessible_get_state_set", P, P)
        _bind(s, "atspi_state_set_contains", I, P, I)
        _bind(s, "atspi_accessible_get_role", I, P, P)
        _bind(s, "atspi_accessible_get_component_iface", P, P)
        _bind(s, "atspi_component_get_accessible_at_point", P, P, I, I, I, P)
        _bind(s, "atspi_component_get_extents", c.POINTER(_Rect), P, I, P)
        _bind(s, "atspi_accessible_get_editable_text_iface", P, P)
        _bind(s, "atspi_accessible_get_text_iface", P, P)
        _bind(s, "atspi_editable_text_insert_text", I, P, I, c.c_char_p, I, P)
        _bind(s, "atspi_text_get_caret_offset", I, P, P)
        _bind(s, "atspi_text_set_caret_offset", I, P, I, P)
        _bind(s, "atspi_text_get_n_selections", I, P, P)
        if s.atspi_init() not in (0, 1):
            raise RuntimeError("AT-SPI")
        s.atspi_set_timeout(200, 300)

    def _pointer(self):
        root, child, x, y, rx, ry, flags = W(), W(), I(), I(), I(), I(), U()
        if not self.x.XQueryPointer(
                self.display, self.root, *(c.byref(p) for p in (root, child, x, y, rx, ry, flags))):
            return 0, 0, 0
        return x.value, y.value, flags.value

    def _mouse_down(self):
        return bool(self._pointer()[2] & 256)  # Button1Mask

    def modifiers_down(self):
        return bool(self._pointer()[2] & (1 | 4 | 8 | 64))

    def _over(self, target):
        x, y, _ = self._pointer()
        with self._owned(self.spi.atspi_accessible_get_component_iface(target.element.ptr)) as component:
            if component:
                box = self.spi.atspi_component_get_extents(component, 0, None)
                if box:
                    try:
                        b = box.contents
                        return b.x <= x < b.x + b.w and b.y <= y < b.y + b.h
                    finally:
                        self.spi.g_free(box)
        return False

    def shortcut_down(self):
        if not self.d_key or self._pointer()[2] & 12 != 12:  # ControlMask | Mod1Mask
            return False
        bitmap = (c.c_ubyte * 32)()
        self.x.XQueryKeymap(self.display, bitmap)
        return bool(bitmap[self.d_key // 8] & (1 << (self.d_key % 8)))

    def _run(self, *args):
        return subprocess.run([self.tool, *args], check=True, timeout=0.5,
                              stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL).stdout

    def _pid(self):
        return int(self._run("getactivewindow", "getwindowpid"))

    @contextmanager
    def _owned(self, p):
        try:
            yield p
        finally:
            if p:
                self.spi.g_object_unref(p)

    def _writable(self, node):
        s = self.spi
        if s.atspi_accessible_get_role(node, None) not in _TEXT_ROLES:
            return False
        with self._owned(s.atspi_accessible_get_state_set(node)) as states:
            return (bool(states) and all(s.atspi_state_set_contains(states, item)
                                         for item in (_FOCUSED, _EDITABLE, _ENABLED, _SHOWING))
                    and not s.atspi_state_set_contains(states, _READ_ONLY))

    def _search(self, node, pid, x, y, seen, deadline, depth=0):
        if node in seen or depth > 32 or len(seen) >= 350 or time.monotonic() > deadline:
            return None
        s = self.spi
        seen.add(node)
        with self._owned(s.atspi_accessible_get_component_iface(node)) as component:
            if component:
                if self._writable(node) and s.atspi_accessible_get_process_id(node, None) == pid:
                    box = s.atspi_component_get_extents(component, 0, None)
                    if box:
                        try:
                            b = box.contents
                            if b.w > 0 and b.h > 0:
                                if not (b.x <= x < b.x + b.w and b.y <= y < b.y + b.h):
                                    x, y = b.x + 8, b.y + min(24, b.h)
                                return Target(*logical(x, y), pid, _Field(s, node))
                        finally:
                            s.g_free(box)
                # Try the clicked path first. A keyboard shortcut may instead
                # originate from a field that isn't under the pointer.
                with self._owned(s.atspi_component_get_accessible_at_point(component, x, y, 0, None)) as p:
                    if p:
                        result = self._search(p, pid, x, y, seen, deadline, depth + 1)
                        if result:
                            return result
        for i in range(min(300, s.atspi_accessible_get_child_count(node, None))):
            if time.monotonic() > deadline or len(seen) >= 350:
                break
            with self._owned(s.atspi_accessible_get_child_at_index(node, i, None)) as child:
                if child:
                    result = self._search(child, pid, x, y, seen, deadline, depth + 1)
                    if result:
                        return result
        return None

    def _focused(self):
        pid = self._pid()
        if pid <= 0 or pid == os.getpid():
            return None
        s = self.spi
        x, y, _ = self._pointer()
        with self._owned(s.atspi_get_desktop(0)) as root:
            if not root:
                return None
            for i in range(s.atspi_accessible_get_child_count(root, None)):
                with self._owned(s.atspi_accessible_get_child_at_index(root, i, None)) as app:
                    if app and s.atspi_accessible_get_process_id(app, None) == pid:
                        s.atspi_accessible_clear_cache(app)
                        return self._search(app, pid, x, y, set(), time.monotonic() + 0.22)
        return None

    def _same(self, target):
        node = target.element.ptr
        self.spi.atspi_accessible_clear_cache(node)
        return (self._writable(node) and self.spi.atspi_accessible_get_process_id(node, None) == target.pid
                and self._pid() == target.pid)

    def _send(self, target, text, key):
        if key:
            if self.modifiers_down():
                raise RuntimeError("Отпустите клавиши Shift, Ctrl, Alt и Super.")
            self._run("key", key)
            return
        # Text goes directly to the checked object. It never appears in the
        # command line or clipboard. Avoid deleting a selection before an
        # insert that may be refused by the application.
        node = target.element.ptr
        s = self.spi
        with self._owned(s.atspi_accessible_get_text_iface(node)) as body, \
                self._owned(s.atspi_accessible_get_editable_text_iface(node)) as editable:
            if not body or not editable:
                raise RuntimeError("Редактор не поддерживает вставку через AT-SPI.")
            if s.atspi_text_get_n_selections(body, None) != 0:
                raise RuntimeError("Снимите выделение текста перед вставкой.")
            pos = s.atspi_text_get_caret_offset(body, None)
            data = text.encode("utf-8")
            if pos < 0 or not s.atspi_editable_text_insert_text(editable, pos, data, len(data), None):
                raise RuntimeError("Поле отклонило вставку.")
            s.atspi_text_set_caret_offset(body, pos + len(text), None)
