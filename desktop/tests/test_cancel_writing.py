"""Cancel a real audio thread without opening the microphone or any external app."""
import sys
import tempfile
import unittest
from threading import Event
from time import monotonic, sleep
from unittest.mock import Mock, patch

from PySide6.QtCore import QPoint, QSettings, QTimer
from PySide6.QtWidgets import QApplication

from lad.audio import Session
from lad.controller import Controller
from lad.targets import Backend


class Stream:
    def __init__(self):
        self.closed = Event()

    def query_devices(self, kind):
        return {"default_samplerate": 16000}

    def InputStream(self, **kwargs):
        return self

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.closed.set()


@unittest.skipUnless(sys.platform == "win32", "Windows editor")
class EditorCancellationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        settings = QSettings(folder.name + "/options.ini", QSettings.IniFormat)
        self.ctrl = Controller(Backend(), settings, test=True)
        self.ctrl.valid_size = lambda _: True
        self.ctrl.models = Mock()
        self.ctrl.session_factory = Mock(side_effect=AssertionError("unexpected dictation"))
        self.panel = self.ctrl.writer
        self.stream = Stream()
        self.loading, self.resume = Event(), Event()
        self.engine = Mock()
        self.addCleanup(self.cleanup)

        def slow_engine():
            self.loading.set()
            self.resume.wait(3)
            return self.engine

        self.ctrl.models.speech.side_effect = slow_engine
        self.thread = Session(audio=self.stream)
        factory = patch("lad.writing_ui.Session", return_value=self.thread)
        self.factory = factory.start()
        self.addCleanup(factory.stop)
        self.panel.present("Первое поле", QPoint(), lambda: True, self.fail)
        self.panel.run("custom")
        self.assertTrue(self.loading.wait(2))

    def cleanup(self):
        self.resume.set()
        self.ctrl.shutdown()
        self.app.processEvents()

    def test_change_field_while_loading_and_ignore_old_callbacks(self):
        self.panel.valid = lambda: False
        self.ctrl.ticks = 9
        tick = Event()
        QTimer.singleShot(0, tick.set)
        self.ctrl.poll()
        self.app.processEvents()
        self.assertTrue(tick.is_set())
        self.assertFalse(self.panel.isVisible())
        self.assertFalse(self.stream.closed.is_set())
        self.assertTrue(self.thread.cancelled)
        self.assertIs(self.panel.draining, self.thread)
        self.ctrl.start()
        self.ctrl.session_factory.assert_not_called()
        self.panel.present("Второе поле", QPoint(), lambda: True, self.fail)
        self.panel.run("custom")
        self.factory.assert_called_once()
        self.thread.partial.emit("Устаревший текст")
        self.assertNotIn("Устаревший", self.panel.message.text())
        self.assertIsNone(self.panel.audio)
        # A different selection can already be using Qwen when the old device closes.
        self.panel.lease = Mock()
        self.ctrl.models.clear.reset_mock()
        self.resume.set()
        deadline = monotonic() + 3
        while self.panel.draining is not None and monotonic() < deadline:
            self.app.processEvents()
            sleep(.01)
        self.assertIsNone(self.panel.draining)
        self.assertTrue(self.stream.closed.is_set())
        self.engine.reset.assert_called_once()
        self.ctrl.models.clear.assert_not_called()
        self.assertEqual(self.panel.preview.toPlainText(), "Второе поле")
        self.panel.lease = None
        next_session = Session(audio=Stream())
        self.factory.return_value = next_session
        self.panel.run("custom")
        self.assertIs(self.panel.audio, next_session)
        self.assertEqual(self.factory.call_count, 2)

    def test_shutdown_releases_model_before_waiting_for_device(self):
        self.ctrl.models.clear.side_effect = self.resume.set
        self.ctrl.shutdown()
        self.assertTrue(self.resume.is_set())
        self.assertTrue(self.thread.isFinished())
        self.assertTrue(self.stream.closed.is_set())
        self.engine.reset.assert_called_once()
