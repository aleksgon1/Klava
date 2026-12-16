"""Focus safety and synthetic input. No test posts global keyboard events."""
import os
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from lad.targets import Backend, Target, create_backend


class TargetTests(unittest.TestCase):
    def setUp(self):
        self.api = Backend()
        self.api.available = True
        self.field = Target(11, 22, os.getpid() + 1, object(), 33)
        self.api._focused = Mock(return_value=self.field)
        self.api._send = Mock()

    def test_click_edge_and_hit_test(self):
        self.api._mouse_down = Mock(side_effect=[False, True, True, False, True])
        self.assertEqual([self.api.clicked() for _ in range(5)], [False, True, False, False, True])
        self.api._over = Mock(side_effect=[False, True])
        self.assertIsNone(self.api.probe_click())
        self.assertIs(self.api.probe_click(), self.field)

    def test_coordinates_can_change(self):
        self.api._focused.return_value = Target(77, 88, self.field.pid, self.field.element, 33)
        self.api.type_text(self.field, "Тест")
        self.api._send.assert_called_once_with(self.field, "Тест", None)
        self.api.press(self.field, "Return")
        self.api._send.assert_called_with(self.field, "", "Return")

    def test_focus_change_and_own_process_are_rejected(self):
        for field in (None, Target(11, 22, self.field.pid, object(), 33),
                      Target(11, 22, self.field.pid, self.field.element, 34),
                      Target(11, 22, os.getpid(), self.field.element, 33)):
            self.api._focused.return_value = field
            with self.assertRaises(RuntimeError):
                self.api.type_text(self.field, "Тест")
            with self.assertRaises(RuntimeError):
                self.api.press(self.field, "BackSpace")
        self.assertIsNone(self.api.probe())
        self.api._send.assert_not_called()

    def test_unavailable_provider_and_bad_key(self):
        self.api._focused.side_effect = OSError("Disconnected")
        self.assertIsNone(self.api.probe())
        self.assertFalse(self.api.same_target(self.field))
        with self.assertRaises(ValueError):
            self.api.press(self.field, "Escape")
        self.api._send.assert_not_called()

    def test_wayland_uses_local_only(self):
        with patch.object(sys, "platform", "linux"), patch.dict(os.environ, {"XDG_SESSION_TYPE": "wayland"}):
            backend = create_backend()
        self.assertFalse(backend.available)
        self.assertIn("Wayland", backend.reason)


class OtherPlatformTests(unittest.TestCase):
    def test_mac_secure_and_read_only(self):
        # Platform-independent fake AX provider; no permissions requested.
        from importlib.util import module_from_spec, spec_from_file_location
        from pathlib import Path
        import lad
        pid = os.getpid() + 1
        attrs = {"AXFocusedUIElement": object(), "AXRole": "AXTextField",
                 "AXSubrole": "AXSecureTextField", "AXEnabled": True, "AXFocused": True}
        ax = Mock()
        ax.AXIsProcessTrusted.return_value = True
        ax.AXUIElementGetPid.return_value = 0, pid
        ax.AXUIElementCopyAttributeValue.side_effect = lambda e, key, _: (0, attrs.get(key))
        ax.AXUIElementIsAttributeSettable.return_value = 0, True
        ax.AXUIElementSetAttributeValue.return_value = 0
        spec = spec_from_file_location("lad.mac_test", Path(lad.__file__).with_name("target_mac.py"))
        mod = module_from_spec(spec)
        with patch.dict(sys.modules, ApplicationServices=ax, Quartz=Mock(),
                        AppKit=Mock(), CoreFoundation=SimpleNamespace(CFEqual=lambda a, b: a is b)):
            spec.loader.exec_module(mod)
        mod._pid = lambda: pid
        mod._anchor = lambda _: (90, 20)
        backend = mod.Mac()
        self.assertIsNone(backend.probe())
        attrs["AXSubrole"] = None
        field = backend.probe()
        self.assertIsNotNone(field)
        backend.type_text(field, "Тест")
        ax.AXUIElementSetAttributeValue.assert_called_once_with(field.element, "AXSelectedText", "Тест")
        ax.AXUIElementIsAttributeSettable.return_value = 0, False
        self.assertFalse(backend.same_target(field))
        requested = [call.args[1] for call in ax.AXUIElementCopyAttributeValue.call_args_list]
        self.assertNotIn("AXValue", requested)
        self.assertNotIn("AXSelectedText", requested)

    def test_linux_direct_insert_and_password(self):
        from lad.target_x11 import X11
        backend = X11.__new__(X11)
        api = backend.spi = Mock()
        pid = os.getpid() + 1
        target = Target(8, 12, pid, SimpleNamespace(ptr=44))
        backend._pid = lambda: pid
        backend._run = Mock()
        api.atspi_accessible_get_process_id.return_value = pid
        api.atspi_accessible_get_role.return_value = 40  # ATSPI_ROLE_PASSWORD_TEXT
        self.assertFalse(backend.same_target(target))
        api.atspi_accessible_get_role.return_value = 79  # ATSPI_ROLE_ENTRY
        api.atspi_state_set_contains.side_effect = lambda _, n: n in (7, 8, 12, 25)
        api.atspi_text_get_caret_offset.return_value = 4
        api.atspi_text_get_n_selections.return_value = 0
        backend.type_text(target, "Ёж")
        args = api.atspi_editable_text_insert_text.call_args.args
        self.assertEqual(args[1:4], (4, "Ёж".encode(), 4))
        self.assertEqual(api.atspi_text_set_caret_offset.call_args.args[1], 6)
        api.atspi_text_get_n_selections.return_value = 1
        with self.assertRaises(RuntimeError):
            backend.type_text(target, "Тест")
        api.atspi_editable_text_insert_text.assert_called_once()
        backend._run.assert_not_called()


@unittest.skipUnless(sys.platform == "win32", "Windows UI Automation")
class WindowsTests(unittest.TestCase):
    def test_unicode_and_special_keys(self):
        from lad.target_win import _events
        items = [item.payload.keyboard for item in _events("Я🇷", None)]
        self.assertEqual([k.scan for k in items], [1071, 1071, 0xD83C, 0xD83C, 0xDDF7, 0xDDF7])
        self.assertEqual([k.flags for k in items], [4, 6] * 3)
        self.assertEqual([e.payload.keyboard.vk for e in _events("", "Return")], [13, 13])

    def test_password_and_read_only_are_never_accepted(self):
        from lad.target_win import Windows
        backend = Windows.__new__(Windows)
        backend.uia = SimpleNamespace(UIA_EditControlTypeId=1, UIA_DocumentControlTypeId=2,
                                      UIA_ValuePatternId=3, IUIAutomationValuePattern=object)
        element = SimpleNamespace(CurrentControlType=1, CurrentIsPassword=True,
                                  CurrentHasKeyboardFocus=True, CurrentIsEnabled=True,
                                  CurrentIsOffscreen=False, GetCurrentPattern=Mock())
        self.assertFalse(backend._writable(element))
        element.GetCurrentPattern.assert_not_called()
        element.CurrentIsPassword = False
        pattern = element.GetCurrentPattern.return_value.QueryInterface.return_value
        pattern.CurrentIsReadOnly = True
        self.assertFalse(backend._writable(element))
        pattern.CurrentIsReadOnly = False
        self.assertTrue(backend._writable(element))

    @unittest.skipUnless(os.getenv("LAD_TEST_WIN32") == "1", "Opt-in hidden Win32 editor")
    def test_hidden_win32_editor(self):
        """Check real UIA patterns on private controls in a hidden child process.

        Focus and visibility are supplied by a test double. Instead of SendInput,
        always address WM_CHAR exclusively to our own verified synthetic field.
        """
        import ctypes as c
        from ctypes import wintypes as w
        import subprocess
        from lad.target_win import Windows

        child = r"""
import ctypes as c
from ctypes import wintypes as w
u = c.WinDLL('user32')
u.CreateWindowExW.restype = w.HWND
parent = u.CreateWindowExW(0, 'STATIC', '', 0x80000000, 0, 0, 460, 170, None, None, None, None)
fields = [u.CreateWindowExW(0, 'EDIT', '', 0x50000000 | flags, 10, 10 + i * 40, 400, 32,
                            w.HWND(parent), None, None, None) for i, flags in enumerate((0, 0x20, 0x800))]
assert parent and all(fields)
print(*fields, flush=True)
msg = w.MSG()
while u.GetMessageW(c.byref(msg), None, 0, 0) > 0:
    u.TranslateMessage(c.byref(msg))
    u.DispatchMessageW(c.byref(msg))
"""
        # A Windows venv launcher may proxy python.exe in a grandchild. Use
        # the base interpreter to verify the field owner's PID unambiguously.
        with subprocess.Popen([sys._base_executable, "-c", child], stdout=subprocess.PIPE,
                              text=True, creationflags=subprocess.CREATE_NO_WINDOW) as worker:
            try:
                first, secure, locked = map(int, worker.stdout.readline().split())
                backend = Windows()
                automation = backend.automation
                api = backend.user
                api.SendMessageW.argtypes = w.HWND, w.UINT, w.WPARAM, w.LPARAM
                api.SendMessageW.restype = c.c_ssize_t

                class Field:
                    CurrentHasKeyboardFocus = True
                    CurrentIsOffscreen = False

                    def __init__(self, hwnd):
                        self.real = automation.ElementFromHandle(hwnd)

                    def __getattr__(self, name):
                        return getattr(self.real, name)

                field = Field(first)
                backend.automation = SimpleNamespace(
                    GetFocusedElement=lambda: field,
                    CompareElements=lambda a, b: automation.CompareElements(a.real, b.real))
                backend._front = lambda: (first, worker.pid)
                backend._down_key = lambda vk: False

                def send(count, batch, size):
                    pid = w.DWORD()
                    api.GetWindowThreadProcessId(first, c.byref(pid))
                    self.assertEqual(pid.value, worker.pid)
                    self.assertIsNone(worker.poll())
                    for event in batch:
                        k = event.payload.keyboard
                        if k.flags == 4:
                            api.SendMessageW(first, 0x102, k.scan, 1)
                    return count

                backend.user = SimpleNamespace(SendInput=send, GetCursorPos=lambda _: False)
                target = backend.probe()
                self.assertIsNotNone(target)
                backend.type_text(target, "Привет!")
                self.assertEqual(api.SendMessageW(first, 0x0E, 0, 0), 7)
                for hwnd in (secure, locked):
                    field = Field(hwnd)
                    self.assertIsNone(backend.probe())
                    self.assertFalse(backend.same_target(target))
            finally:
                worker.terminate()
