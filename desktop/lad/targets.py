"""Focus-bound external input. Only the focused accessible field is eligible.

Call from the Qt GUI thread. An unavailable backend leaves local editing usable.
Editable dictation verifies its own range. Explicit editing reads only the
selected passage. No clipboard, window titles or typed key history are collected.
"""
from __future__ import annotations

import os
import sys
from dataclasses import dataclass, field


@dataclass(frozen=True)
class Target:
    x: int
    y: int
    pid: int
    # Hold the accessibility object, not a point at which a future click could land.
    element: object = field(repr=False)
    window: int = 0


def logical(x: int, y: int) -> tuple[int, int]:
    """Physical UIA/X11 coordinates to Qt's per-screen logical geometry."""
    from PySide6.QtGui import QGuiApplication

    if QGuiApplication.instance() is not None:
        for screen in QGuiApplication.screens():
            g = screen.geometry()
            scale = screen.devicePixelRatio()
            dx, dy = x - g.x(), y - g.y()
            if 0 <= dx < g.width() * scale and 0 <= dy < g.height() * scale:
                return g.x() + round(dx / scale), g.y() + round(dy / scale)
    return x, y


class Backend:
    available = False
    reason = "Системный ввод недоступен. Используйте редактор Клавдии."
    _down = False

    def _mouse_down(self) -> bool:
        return False

    def clicked(self) -> bool:
        if not self.available:
            return False
        try:
            down = self._mouse_down()
        except Exception:
            down = False
        edge, self._down = down and not self._down, down
        return edge

    def shortcut_down(self) -> bool:
        return False

    def modifiers_down(self) -> bool:
        return False

    def _over(self, target: Target) -> bool:
        return False

    def probe_click(self) -> Target | None:
        target = self.probe()
        try:
            if target and self._over(target):
                return target
        except Exception:
            pass
        return None

    def _focused(self) -> Target | None:
        return None

    def probe(self) -> Target | None:
        if self.available:
            try:
                target = self._focused()
                if target and target.pid > 0 and target.pid != os.getpid():
                    return target
            except Exception:
                # A provider disappearing mid-query is normal when windows close.
                pass
        return None

    def _same(self, target: Target) -> bool:
        current = self.probe()
        return bool(current and target.pid == current.pid and target.window == current.window
                    and self._equal(target.element, current.element))

    def _equal(self, a: object, b: object) -> bool:
        return a == b

    def same_target(self, target: Target) -> bool:
        try:
            return bool(self.available and target and target.pid > 0
                        and target.pid != os.getpid() and self._same(target))
        except Exception:
            return False

    def _check(self, target: Target) -> None:
        if not self.same_target(target):
            raise RuntimeError("Поле ввода изменилось или недоступно.")

    def begin_live(self, target: Target):
        """Only backends with inline dictation override the final-only default."""
        return None

    def type_text(self, target: Target, text: str) -> None:
        if not text:
            return
        if "\x00" in text:
            raise ValueError("Некорректный символ в тексте.")
        self._deliver(target, text, None)

    def press(self, target: Target, key: str) -> None:
        if key not in ("BackSpace", "Return", "Left", "Right", "Tab"):
            raise ValueError("Неизвестная клавиша.")
        self._deliver(target, "", key)

    def _deliver(self, target: Target, text: str, key: str | None) -> None:
        self._check(target)
        try:
            self._send(target, text, key)
        except RuntimeError:
            raise
        except Exception:
            raise RuntimeError("Не удалось подтвердить ввод в поле.") from None

    def _send(self, target: Target, text: str, key: str | None) -> None:
        raise RuntimeError(self.reason)


def create_backend() -> Backend:
    try:
        if sys.platform == "win32":
            from .target_win import Windows
            return Windows()
        if sys.platform == "darwin":
            from .target_mac import Mac
            return Mac()
        if sys.platform.startswith("linux"):
            if os.getenv("XDG_SESSION_TYPE", "").lower() == "wayland" or os.getenv("WAYLAND_DISPLAY"):
                backend = Backend()
                backend.reason = "В Wayland доступен редактор Клавдии. Для системного ввода нужен сеанс X11."
                return backend
            if os.getenv("DISPLAY"):
                from .target_x11 import X11
                return X11()
    except Exception:
        backend = Backend()
        if sys.platform.startswith("linux"):
            backend.reason = "Для внешних полей включите AT-SPI и установите libatspi, libX11 и xdotool."
        return backend
    return Backend()
