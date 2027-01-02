"""Controller and real audio-thread regression tests. No live input devices."""
import os
import sys
import tempfile
import unittest
import wave
from pathlib import Path
from time import monotonic
from unittest.mock import patch

import numpy as np
import soxr
from PySide6.QtCore import QSettings, QThread, Signal, Qt
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication, QLabel

from lad.audio import Session
from lad.controller import Controller
from lad.targets import Backend, Target


class FakeBackend(Backend):
    available = True
    field = Target(45, 50, 1234, object())

    def __init__(self):
        self.sent = []

    def _focused(self):
        return self.field

    def _send(self, target, text, key):
        self.sent.append(text or key)


class Utterance(QThread):
    opened = Signal()
    level = Signal(float)
    partial = Signal(str)
    cancelled = False
    error = ""
    text = "Вторая фраза."

    def __init__(self, engine):
        super().__init__()
        self.engine = engine

    def run(self):
        self.opened.emit()
        self.partial.emit("Втор")
        self.partial.emit("Вторая фра")
        self.exec()

    def stop(self, cancel=False):
        self.cancelled = cancel
        self.quit()


class ControllerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = str(Path(folder.name) / "settings.ini")
        self.api = FakeBackend()
        self.ctrl = Controller(self.api, QSettings(self.path, QSettings.IniFormat),
                               Utterance, test=True)
        self.w = self.ctrl.window
        self.ctrl.show()
        self.app.processEvents()
        self.addCleanup(self.cleanup)

    def cleanup(self):
        self.ctrl.shutdown()
        self.w.hide()
        self.ctrl.popup.hide()
        if self.ctrl.keyboard:
            self.ctrl.keyboard.hide()
        self.app.processEvents()

    def until(self, check):
        limit = monotonic() + 5
        while not check() and monotonic() < limit:
            QTest.qWait(10)
        self.assertTrue(check())

    def test_app_name(self):
        from lad import __version__

        self.assertEqual(self.w.windowTitle(), "Клавдия · Диктовка")
        title = self.w.findChild(QLabel, "name")
        self.assertEqual(title.text(), "Клавдия")
        self.assertEqual(title.toolTip(), f"Клавдия {__version__}")
        self.w.keys.setChecked(True)
        self.assertEqual(self.ctrl.keyboard.windowTitle(), "Клавдия · Клавиатура")

    @unittest.skipUnless(sys.platform == "win32", "Windows local resume")
    def test_pause_local_continues_once_with_stable_draft(self):
        self.ctrl.start()
        self.until(lambda: self.w.editor.toPlainText() == "Вторая фра")
        self.ctrl.session.text = "Первое."
        self.w.pause.click()
        self.until(lambda: self.ctrl.session is None)
        self.assertIsNotNone(self.ctrl.paused)
        self.assertTrue(self.w.action.text().endswith("Продолжить"))
        self.w.action.click()
        self.until(lambda: self.w.editor.toPlainText() == "Первое. Вторая фра")
        self.ctrl.stop()
        self.until(lambda: self.ctrl.session is None)
        self.assertEqual(self.w.editor.toPlainText(), "Первое. Вторая фраза.")
        self.assertIsNone(self.ctrl.paused)

    @unittest.skipUnless(sys.platform == "win32", "Windows pending multi-word input")
    def test_start_keeps_unconfirmed_gesture(self):
        self.w.keys.setChecked(True)
        kb = self.ctrl.keyboard
        kb._parts = [["сегодня"], ["вечером"]]
        self.ctrl.start()
        self.assertIsNone(self.ctrl.session)
        self.assertEqual(kb._pending_gesture(), "сегодня вечером")
        self.assertIn("Подтвердите", kb._message)

    @unittest.skipUnless(sys.platform == "win32", "Windows keyboard warm-up")
    def test_visible_keys_speech_first_editor_after_input_clear_on_hide(self):
        with patch.object(self.ctrl, "models") as pool, \
                patch("lad.controller.runtime_dir", return_value=Path.cwd()), \
                patch.object(self.ctrl, "valid_size", return_value=True):
            self.ctrl.refresh_model()
            self.w.keys.setChecked(True)
            self.app.processEvents()
            pool.prepare_speech.assert_called_once_with()
            pool.prepare_editor.assert_not_called()
            self.w.editor.insertPlainText("К")
            self.app.processEvents()
            pool.prepare_editor.assert_called_with(self.ctrl.model_path)
            pool.clear.assert_not_called()
            self.w.keys.setChecked(False)
            self.app.processEvents()
            pool.clear.assert_called_once_with()
            pool.prepare_editor.reset_mock()
            self.w.editor.insertPlainText("л")
            pool.prepare_editor.assert_not_called()

    @unittest.skipUnless(sys.platform == "win32", "Windows local file selection")
    def test_optional_model_preference_and_switch(self):
        with patch("lad.controller.QFileDialog.getOpenFileName", return_value=(self.path, "")), \
                patch("lad.controller.runtime_dir", return_value=Path.cwd()):
            self.ctrl.choose_model()
            self.assertFalse(self.ctrl.settings.contains("qwen_model"))
            with patch.object(self.ctrl, "valid_size", return_value=True):
                self.ctrl.choose_model()
                self.assertTrue(self.w.neural.isChecked())
                self.w.fillers.click()
                self.assertFalse(self.w.neural.isEnabled())
                self.w.fillers.click()
                self.assertTrue(self.w.neural.isChecked())
                self.w.neural.click()
                self.ctrl.refresh_model()
                self.assertFalse(self.w.neural.isChecked())
                self.assertEqual(self.ctrl.settings.value("qwen_model"), str(Path(self.path)))

    def test_default_and_opt_in(self):
        self.assertFalse(self.w.keys.isChecked())
        self.assertFalse(self.w.mic.isChecked())
        self.assertTrue(self.w.fillers.isChecked())
        self.assertEqual(self.w.fillers.accessibleName(), "Убирать слова-паразиты")
        self.ctrl.local_mic()
        self.assertFalse(self.ctrl.popup.isVisible())
        self.w.mic.setChecked(True)
        self.ctrl.local_mic()
        self.assertTrue(self.ctrl.popup.isVisible())
        self.assertTrue(self.ctrl.popup.windowFlags() & Qt.WindowDoesNotAcceptFocus)
        self.w.mic.setChecked(False)
        self.assertFalse(self.ctrl.popup.isVisible())
        self.w.keys.setChecked(True)
        self.assertTrue(self.ctrl.keyboard.isVisible())
        self.ctrl.keyboard.close()
        self.assertFalse(self.w.keys.isChecked())

    @patch("lad.controller.clean_dictation", return_value="Завтра приду.")
    def test_clean_only_final_dictation_and_preserve_manual_text(self, clean):
        editor = self.w.editor
        editor.insertPlainText("Эм, мой текст.")
        self.ctrl.start()
        self.until(lambda: editor.toPlainText() == "Эм, мой текст. Вторая фра")
        self.ctrl.session.text = "Эм, завтра приду."
        clean.assert_not_called()
        self.ctrl.stop()
        self.until(lambda: self.ctrl.session is None)
        clean.assert_called_once_with("Эм, завтра приду.")
        self.assertEqual(editor.toPlainText(), "Эм, мой текст. Завтра приду.")
        editor.undo()
        self.assertEqual(editor.toPlainText(), "Эм, мой текст.")

    @patch("lad.controller.clean_dictation", return_value="Завтра приду.")
    def test_external_cleanup_once_even_if_focus_moves(self, clean):
        for move_focus in (False, True):
            clean.reset_mock()
            self.api.sent.clear()
            self.ctrl.start(self.api.field)
            self.until(lambda: self.ctrl.popup.preview.text() == "Вторая фра")
            clean.assert_not_called()
            self.ctrl.session.text = "Эм, завтра приду."
            if move_focus:
                self.api.field = Target(45, 50, 1234, object())
            self.ctrl.stop()
            self.until(lambda: self.ctrl.session is None)
            clean.assert_called_once_with("Эм, завтра приду.")
            self.assertEqual(self.api.sent, [] if move_focus else ["Завтра приду."])
            self.assertEqual(self.w.editor.toPlainText(), "Завтра приду." if move_focus else "")

    @patch("lad.controller.clean_dictation")
    def test_cleanup_opt_out_survives_restart(self, clean):
        self.w.fillers.click()
        self.ctrl.settings.sync()
        settings = QSettings(self.path, QSettings.IniFormat)
        self.assertEqual(settings.allKeys(), ["remove_fillers"])
        next_ctrl = Controller(self.api, settings, Utterance, test=True)
        self.addCleanup(next_ctrl.shutdown)
        self.assertFalse(next_ctrl.window.fillers.isChecked())
        next_ctrl.start()
        self.until(lambda: next_ctrl.window.editor.toPlainText() == "Вторая фра")
        next_ctrl.session.text = "Эм, завтра приду."
        next_ctrl.stop()
        self.until(lambda: next_ctrl.session is None)
        clean.assert_not_called()
        self.assertEqual(next_ctrl.window.editor.toPlainText(), "Эм, завтра приду.")

    @patch("lad.controller.clean_dictation")
    def test_no_cleanup_of_cancelled_or_interrupted_dictation(self, clean):
        for cancel in (True, False):
            self.ctrl.start()
            self.until(lambda: self.w.editor.toPlainText() == "Вторая фра")
            self.ctrl.session.text = "Эм, завтра"
            if not cancel:
                self.ctrl.session.error = "Пропуск звука."
            self.ctrl.stop(cancel)
            self.until(lambda: self.ctrl.session is None)
            clean.assert_not_called()
            self.assertEqual(self.w.editor.toPlainText(), "" if cancel else "Эм, завтра")

    def test_partial_cancel_undo_and_settings(self):
        self.w.editor.setPlainText("Тест")
        self.w.editor.selectAll()
        self.w.action.click()
        self.until(lambda: self.w.editor.toPlainText() == "Вторая фра")
        self.ctrl.cancel()
        self.until(lambda: self.ctrl.session is None)
        self.assertEqual(self.w.editor.toPlainText(), "Тест")
        self.w.editor.selectAll()
        self.ctrl.start()
        self.until(lambda: self.w.editor.toPlainText() == "Вторая фра")
        self.ctrl.stop()
        self.until(lambda: self.ctrl.session is None)
        self.assertEqual(self.w.editor.toPlainText(), Utterance.text)
        self.w.editor.undo()
        self.assertEqual(self.w.editor.toPlainText(), "Тест")
        self.w.mic.setChecked(True)
        self.ctrl.settings.sync()
        self.assertEqual(self.ctrl.settings.allKeys(), ["mic"])

    def test_target_changed_keeps_text_in_editor(self):
        self.ctrl.start(self.api.field)
        self.until(lambda: self.ctrl.popup.preview.text() == "Вторая фра")
        self.api.field = Target(45, 50, 1234, object())
        self.ctrl.stop()
        self.until(lambda: self.ctrl.session is None)
        self.assertFalse(self.api.sent)
        self.assertIn(Utterance.text, self.w.editor.toPlainText())

    def test_external_final_once(self):
        self.ctrl.start(self.api.field)
        self.until(lambda: self.ctrl.popup.preview.text() == "Вторая фра")
        self.assertEqual(self.api.sent, [])
        self.ctrl.stop()
        self.until(lambda: self.ctrl.session is None)
        self.assertEqual(self.api.sent, [Utterance.text])
        self.assertFalse(self.w.editor.toPlainText())


class Input:
    active = True

    def __init__(self, samples, rate):
        self.samples, self.rate = samples, rate

    def query_devices(self, kind):
        return {"default_samplerate": self.rate}

    def InputStream(self, samplerate, channels, dtype, blocksize, callback):
        self.callback = callback
        self.block = blocksize
        return self

    def __enter__(self):
        for i in range(0, len(self.samples), self.block):
            part = self.samples[i:i + self.block]
            self.callback(part[:, None], len(part), None, False)
        self.session.stop()
        return self

    def __exit__(self, *args):
        pass


class Collector:
    def __init__(self):
        self.total = 0

    def accept(self, data):
        self.total += len(data)
        return ""

    def finish(self):
        return str(self.total)

    def reset(self):
        self.total = 0


class InputTest(unittest.TestCase):
    def test_supported_rates_and_tail(self):
        for rate in (16000, 44100, 48000):
            source = Input(np.zeros(rate, np.float32), rate)
            task = source.session = Session(Collector(), source)
            task.run()
            self.assertEqual(task.error, "")
            self.assertEqual(task.text, "16000")

    @unittest.skipUnless(os.getenv("LAD_TEST_AUDIO_DIR"), "Requires synthetic WAV fixture")
    def test_synthetic_from_device_rate_to_text(self):
        import hashlib
        clip = Path(os.environ["LAD_TEST_AUDIO_DIR"]) / "ru.wav"
        self.assertEqual(hashlib.sha256(clip.read_bytes()).hexdigest(),
                         "217aa94ced2acc1b8eb20b5fec556f73fba83a11e3f5ca2c05c78576d0fd4b0f")
        with wave.open(str(clip)) as wav:
            data = np.frombuffer(wav.readframes(wav.getnframes()), "<i2").astype(np.float32) / 32768
        source = Input(soxr.resample(data, 16000, 48000), 48000)
        task = source.session = Session(audio=source)
        task.start()
        self.assertTrue(task.wait(30000))
        self.assertEqual(task.error, "")
        self.assertIn("Сегодня хорошая погода", task.text)
