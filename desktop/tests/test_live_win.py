"""In-memory Windows text provider. Never posts keystrokes to an application."""
import os
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from PySide6.QtCore import QObject, QSettings, Signal
from PySide6.QtWidgets import QApplication

from lad.controller import Controller
from lad.targets import Target


class Recording(QObject):
    opened = Signal()
    level = Signal(float)
    partial = Signal(str)
    finished = Signal()
    text = error = ""
    cancelled = False

    def __init__(self, engine):
        super().__init__()
        self.engine = engine

    def start(self):
        self.opened.emit()

    def say(self, text):
        self.text = text
        self.partial.emit(text)

    def stop(self, cancel=False):
        self.cancelled = cancel
        self.finished.emit()


class Range:
    def __init__(self, model, endpoints):
        self.model = model
        self.edges = list(endpoints)

    def Clone(self):
        return Range(self.model, self.edges)

    def CompareEndpoints(self, endpoint, other, dest):
        return self.edges[endpoint] - other.edges[dest]

    def MoveEndpointByRange(self, endpoint, other, dest):
        self.edges[endpoint] = other.edges[dest]

    def MoveEndpointByUnit(self, endpoint, unit, count):
        self.edges[endpoint] += count
        return count

    def GetText(self, limit):
        a, b = self.edges
        return self.model.document[a:b][:limit]

    def Select(self):
        self.model.selection = tuple(self.edges)


@unittest.skipUnless(sys.platform == "win32", "Windows live dictation")
class LiveInputTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        from lad.target_win import Windows
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        settings = QSettings(folder.name + "/settings.ini", QSettings.IniFormat)
        self.document = "До  после"
        self.selection = (3, 3)
        self.field = Target(50, 55, os.getpid() + 1, object(), 1)
        self.sent = []
        self.api = Windows.__new__(Windows)
        self.api._same = lambda field: field is self.field
        self.api._send = self.send
        self.api._down_key = lambda _: False
        self.api.live_pattern = lambda target: SimpleNamespace(GetSelection=lambda: SimpleNamespace(
            Length=1, GetElement=lambda i: Range(self, self.selection)))
        self.ctrl = Controller(self.api, settings, Recording, test=True)
        self.addCleanup(self.cleanup)

    def cleanup(self):
        if self.ctrl.session:
            self.ctrl.cancel()
        self.ctrl.shutdown()
        self.ctrl.popup.hide()
        self.ctrl.window.hide()
        self.app.processEvents()

    def send(self, target, text, key):
        self.assertIs(target, self.field)
        a, b = self.selection
        if key:
            self.assertEqual(key, "BackSpace")
            self.assertLess(a, b)
        self.sent.append(text or key)
        self.document = self.document[:a] + text + self.document[b:]
        self.selection = (a + len(text),) * 2

    def test_mic_streams_deltas_and_final_without_a_second_copy(self):
        self.ctrl.candidate = self.field
        self.ctrl.bubble_clicked()
        rec = self.ctrl.session
        rec.say("Прив")
        self.assertEqual(self.document, "До Прив после")
        rec.say("Привет")
        rec.say("Привет")
        self.assertEqual(self.document, "До Привет после")
        self.assertNotIn("Привет", self.ctrl.popup.preview.text())
        rec.text = "Привет!"
        self.ctrl.bubble_clicked()
        self.assertEqual(self.sent, ["Прив", "ет", "!"])
        self.assertEqual(self.document, "До Привет! после")
        self.assertEqual(self.ctrl.window.editor.toPlainText(), "")

    def test_revision_cleanup_and_cancel_only_touch_our_range(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Слово")
        self.ctrl.session.say("Слова")
        self.assertEqual(self.document, "До Слова после")
        self.ctrl.cancel()
        self.assertEqual(self.document, "До  после")
        self.ctrl.start(self.field)
        self.ctrl.session.say("Эм, завтра приду.")
        with patch("lad.controller.clean_dictation", return_value="Завтра приду."):
            self.ctrl.stop()
        self.assertEqual(self.document, "До Завтра приду. после")

    def test_moved_cursor_stops_without_deletions(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Раз")
        self.selection = (0, 0)
        self.ctrl.session.say("Раз два")
        self.assertIsNone(self.ctrl.session)
        self.assertEqual(self.document, "До Раз после")
        self.assertEqual(self.sent, ["Раз"])
        self.assertIn("Раз два", self.ctrl.window.editor.toPlainText())

    def test_field_changed_before_next_packet(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Раз")
        self.field = Target(0, 0, self.field.pid, object(), 1)
        self.ctrl.ticks = 5
        self.ctrl.poll()
        self.assertIsNone(self.ctrl.session)
        self.assertEqual(self.sent, ["Раз"])

    def test_equal_length_manual_change_prevents_undo(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Наш")
        self.document = "До Ваш после"
        self.ctrl.cancel()
        self.assertEqual(self.document, "До Ваш после")
        self.assertEqual(self.sent, ["Наш"])

    def test_append_only_control_is_live_and_never_backspaces(self):
        self.api.live_pattern = lambda _: None
        self.ctrl.start(self.field)
        self.ctrl.session.say("Эм, завтра")
        self.assertEqual(self.document, "До Эм, завтра после")
        self.ctrl.session.text = "Эм, завтра приду."
        with patch("lad.controller.clean_dictation", return_value="Завтра приду."):
            self.ctrl.stop()
        self.assertEqual(self.sent, ["Эм, завтра", " приду."])
        self.ctrl.start(self.field)
        self.ctrl.session.say(" Ещё")
        self.ctrl.cancel()
        self.assertEqual(self.document, "До Эм, завтра приду. Ещё после")
