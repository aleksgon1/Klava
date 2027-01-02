"""In-memory Windows text provider. Never posts keystrokes to an application."""
import os
import sys
import tempfile
import unittest
from pathlib import Path
from time import monotonic, sleep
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
        before = self.edges[endpoint]
        self.edges[endpoint] = min(len(self.model.document), max(0, before + count))
        return self.edges[endpoint] - before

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
        self.api.live_pattern = lambda target: SimpleNamespace(
            DocumentRange=Range(self, (0, len(self.document))),
            GetSelection=lambda: SimpleNamespace(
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

    def test_voice_choices_stay_in_the_verified_external_range(self):
        from lad.repairs import find_repairs, render
        source = "Встретимся во вторник, ой, в среду, в 3. Нет, в 4 часа дня."
        changes = find_repairs(source)
        self.ctrl.candidate = self.field
        self.ctrl.bubble_clicked()
        rec = self.ctrl.session
        rec.say(source)
        rec.cleaned = render(source, changes, set())
        rec.polish = SimpleNamespace(failed=False, review=(source, changes))
        self.ctrl.bubble_clicked()
        panel = self.ctrl.review
        self.assertTrue(panel.isVisible())
        self.assertEqual(self.document, "До Встретимся в среду, в 16:00. после")
        panel.rows[0][0].click()
        self.assertEqual(self.document, "До Встретимся во вторник, в 16:00. после")
        panel.rows[1][0].click()
        self.assertEqual(self.document, "До Встретимся во вторник, в 15:00. после")
        panel.original.click()
        self.assertEqual(self.document, "До " + source + " после")
        panel.rows[0][2].click()
        self.assertEqual(self.document, "До Встретимся в среду, в 15:00. после")
        self.selection = (1, 1)
        panel.rows[1][2].click()
        self.assertFalse(panel.isVisible())
        self.assertEqual(self.document, "До Встретимся в среду, в 15:00. после")
        self.assertEqual(self.selection, (1, 1))
        self.assertEqual(self.ctrl.window.editor.toPlainText(), "")

    @unittest.skipUnless(os.getenv("KLAVDIA_QWEN_TEST_MODEL"), "Requires local Qwen")
    def test_real_editor_updates_owned_external_range_during_silence_then_finishes(self):
        import numpy as np
        from lad.audio import Session
        first = "Собственно говоря, я не могу в 15:30."

        class Audio:
            active = True
            def query_devices(self, kind):
                return {"default_samplerate": 16000}
            def InputStream(self, **options):
                self.callback = options["callback"]
                return self
            def __enter__(self):
                self.callback(np.zeros((1280, 1), np.float32), 1280, None, False)
                return self
            def __exit__(self, *exc):
                self.active = False

        audio = Audio()
        def wait(check):
            limit = monotonic() + 20
            while not check() and monotonic() < limit:
                if audio.active and hasattr(audio, "callback"):
                    audio.callback(np.zeros((1280, 1), np.float32), 1280, None, False)
                self.app.processEvents()
                sleep(.06)
            self.assertTrue(check(), (self.document, self.ctrl.window.hint.text()))

        fake = SimpleNamespace(accept=lambda _: first + " Я как бы хотел",
                               finish=lambda: first + " Я как бы хотел уточнить",
                               reset=lambda: None)
        self.ctrl.model_path = Path(os.environ["KLAVDIA_QWEN_TEST_MODEL"])
        self.ctrl.refresh_model()
        self.ctrl.session_factory = lambda engine: Session(audio=audio)
        with patch("lad.warm.Engine", return_value=fake):
            self.ctrl.start(self.field)
            wait(lambda: self.document == "До Я не могу в 15:30. Я как бы хотел после")
            self.ctrl.stop()
            wait(lambda: self.ctrl.session is None)
        self.assertFalse(audio.active)
        self.assertEqual(self.document, "До Я не могу в 15:30. Я хотел уточнить после")
        self.assertEqual(self.ctrl.window.editor.toPlainText(), "")
        self.assertIsNone(self.ctrl.models._speech)
        self.assertIsNone(self.ctrl.models._editor)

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

    def start_chat(self, content, position):
        self.document = content
        self.selection = (position, position)
        self.field = Target(50, 55, self.field.pid, SimpleNamespace(CurrentFrameworkId="Chrome"), 1)
        self.ctrl.start(self.field)

    def test_chat_placeholder_disappears_and_dom_rebuilds(self):
        self.start_chat("Ask anything\n", 12)
        recording = self.ctrl.session
        with patch.object(self.api, "_send") as first:
            recording.say("Привет")
            first.assert_called_once_with(self.field, "Привет", None)
        # Chromium drops the generated placeholder and replaces the paragraph.
        self.document = "Привет"
        self.selection = (6, 6)
        recording.say("Привет всем")
        self.assertEqual(self.document, "Привет всем")
        recording.say("Привет вам!")
        self.assertEqual(self.document, "Привет вам!")
        self.ctrl.cancel()
        self.assertEqual(self.document, "")
        self.assertEqual(self.sent, [" всем", "ам!", "BackSpace"])

    def test_chat_replaced_node_preserves_existing_message(self):
        self.start_chat("Уже есть. ", 10)
        self.ctrl.session.say("Привет")
        self.ctrl.live.origin.edges = [1, 1]
        self.ctrl.session.say("Привет всем")
        self.assertEqual(self.document, "Уже есть. Привет всем")
        self.ctrl.cancel()
        self.assertEqual(self.document, "Уже есть. ")

    def test_chat_caret_moved_to_identical_earlier_word_stops(self):
        self.start_chat("Раз ", 4)
        self.ctrl.session.say("Раз")
        self.selection = (3, 3)
        self.ctrl.session.say("Раз два")
        self.assertIsNone(self.ctrl.session)
        self.assertEqual(self.document, "Раз Раз")
        self.assertEqual(self.sent, ["Раз"])

    def test_chat_middle_never_rebinds_to_matching_end(self):
        self.start_chat(" Раз", 0)
        self.ctrl.session.say("Раз")
        self.selection = (7, 7)
        self.ctrl.cancel()
        self.assertEqual(self.document, "Раз Раз")
        self.assertEqual(self.sent, ["Раз"])

    def test_chat_middle_keeps_both_sides_when_bookmark_is_lost(self):
        self.start_chat("До  после", 3)
        self.ctrl.session.say("Привет")
        self.ctrl.live.origin.edges = [1, 1]
        self.ctrl.session.say("Привет всем")
        self.assertEqual(self.document, "До Привет всем после")
        self.ctrl.cancel()
        self.assertEqual(self.document, "До  после")

    def test_chat_cancel_never_erases_identical_manual_suffix(self):
        for before in ("", "Мой текст. "):
            with self.subTest(before=before):
                self.start_chat(before, len(before))
                self.ctrl.session.say("Раз")
                self.document += " Раз"
                self.selection = (len(self.document),) * 2
                self.ctrl.cancel()
                self.assertEqual(self.document, before + "Раз Раз")
                self.assertEqual(self.sent, ["Раз"])
                self.sent.clear()

    def test_chat_selection_lags_one_read_during_cancel(self):
        self.start_chat("", 0)
        self.ctrl.session.say("Привет")
        pattern = self.api.live_pattern
        pending = [True]
        def delayed(target):
            result = pattern(target)
            if self.selection == (0, 6) and pending:
                pending.pop()
                result.GetSelection = lambda: SimpleNamespace(
                    Length=1, GetElement=lambda i: Range(self, (6, 6)))
            return result
        self.api.live_pattern = delayed
        self.ctrl.cancel()
        self.assertEqual(self.document, "")
        self.assertEqual(self.sent, ["Привет", "BackSpace"])

    def test_chat_manual_edit_and_selection_prevent_cancel(self):
        for selection in ((6, 6), (0, 6)):
            with self.subTest(selection=selection):
                self.start_chat("", 0)
                self.ctrl.session.say("Привет")
                self.document = "Ответ!" if selection[0] else "Привет"
                self.selection = selection
                self.ctrl.cancel()
                self.assertEqual(self.sent, ["Привет"])
                self.sent.clear()

    def test_field_changed_before_next_packet(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Раз")
        self.field = Target(0, 0, self.field.pid, object(), 1)
        self.ctrl.ticks = 5
        self.ctrl.poll()
        self.assertIsNone(self.ctrl.session)
        self.assertEqual(self.sent, ["Раз"])

    def test_pause_resume_and_cancel_touch_only_new_phrases(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Раз")
        self.ctrl.popup.pause.click()
        self.assertIsNone(self.ctrl.session)
        self.assertTrue(self.ctrl.resume_prompt)
        self.ctrl.bubble_clicked()
        self.ctrl.session.say("два")
        self.ctrl.session.say("два три")
        self.assertEqual(self.document, "До Раз два три после")
        self.ctrl.cancel()
        self.assertEqual(self.document, "До Раз после")

    def test_resume_after_focus_loss_verifies_field_and_previous_text(self):
        original = self.field
        self.ctrl.start(original)
        self.ctrl.session.say("Первое.")
        self.field = Target(1, 1, original.pid, object(), 1)
        self.ctrl.ticks = 5
        self.ctrl.poll()
        self.assertIsNone(self.ctrl.session)
        self.ctrl.resume()
        self.assertIsNone(self.ctrl.session)
        self.field = original
        self.document = "До Меняли. после"
        self.ctrl.resume()
        self.assertIsNone(self.ctrl.session)
        self.document = "До Первое. после"
        self.ctrl.hotkey()
        self.ctrl.session.say("Второе.")
        self.ctrl.stop()
        self.assertEqual(self.document, "До Первое. Второе. после")
        self.assertEqual(self.ctrl.window.editor.toPlainText(), "")

    def test_expired_or_unverified_range_never_resumes(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Раз")
        self.ctrl.pause()
        self.ctrl.paused.expires = 0
        self.ctrl.resume()
        self.assertIsNone(self.ctrl.session)
        self.ctrl.forget_pause()
        self.api.live_pattern = lambda _: None
        self.ctrl.start(self.field)
        self.ctrl.session.say("Два")
        self.ctrl.stop()
        self.assertIsNone(self.ctrl.paused)
        self.assertEqual(self.sent, ["Раз", "Два"])

    def test_changed_field_does_not_trap_dictation_hotkey(self):
        self.ctrl.start(self.field)
        self.ctrl.session.say("Раз")
        self.ctrl.pause()
        self.selection = (0, 0)
        self.ctrl.hotkey()
        self.assertIsNone(self.ctrl.session)
        self.assertIsNone(self.ctrl.paused)
        self.assertEqual(self.sent, ["Раз"])
        self.api.probe = lambda: self.field
        self.ctrl.hotkey()
        self.ctrl.session.say("Два ")
        self.ctrl.stop()
        self.assertEqual(self.document, "Два До Раз после")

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
