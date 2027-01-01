import os
from pathlib import Path
from threading import Event, Thread
import unittest
from unittest.mock import Mock, patch

from lad.warm import WarmModels


class _Editor:
    def __init__(self):
        self.loading, self.loaded = Event(), Event()
        self.started, self.reply = Event(), Event()
        self.cancelled, self.closed = Event(), Event()
        self.reply.set()

    def warmup(self):
        self.loading.set()
        return self.loaded.wait(3) and not self.cancelled.is_set()

    def generate(self, prompt, max_tokens):
        self.started.set()
        return "-" if self.reply.wait(3) else ""

    def cancel(self):
        self.cancelled.set()
        self.loaded.set()
        self.reply.set()

    def close(self):
        self.closed.set()


class WarmTests(unittest.TestCase):
    def setUp(self):
        self.models = WarmModels()
        self.addCleanup(self.models.clear)
        self.path = Path("model.gguf")

    def test_speech_preload_retries_error_and_resets_on_reuse(self):
        first, second = Mock(), Mock()
        with patch("lad.warm.Engine", side_effect=[OSError(), first, second]) as load:
            self.models.prepare_speech()
            self.assertIs(first, self.models.speech())
            self.models.prepare_speech()
            self.assertIs(first, self.models.speech())
            self.assertEqual(2, first.reset.call_count)
            self.models.clear()
            self.assertIs(second, self.models.speech())
            self.assertEqual(3, load.call_count)

    def test_clear_during_speech_load_detaches_old_model(self):
        loading, release, next_load = Event(), Event(), Event()
        second = Mock()

        def slow_load(folder):
            if loading.is_set():
                next_load.set()
                return second
            loading.set()
            release.wait(3)
            return Mock()

        with patch("lad.warm.Engine", side_effect=slow_load) as load:
            self.models.prepare_speech()
            self.models.prepare_speech()
            self.assertTrue(loading.wait(2))
            self.assertEqual(1, load.call_count)
            self.models.clear()
            self.models.prepare_speech()
            self.assertFalse(next_load.wait(0.1))
            release.set()
            self.assertIs(second, self.models.speech())
            self.assertTrue(next_load.is_set())

    def test_editor_waits_for_speech_and_can_cancel_before_loading(self):
        loading, release = Event(), Event()

        def slow_load(folder):
            loading.set()
            release.wait(3)
            return Mock()

        model = _Editor()
        model.loaded.set()
        with patch("lad.warm.Engine", side_effect=slow_load), \
                patch("lad.warm.Qwen", return_value=model) as load:
            self.models.prepare_speech()
            self.assertTrue(loading.wait(2))
            first = self.models.editor(self.path)
            self.assertFalse(model.loading.wait(0.1))
            first.cancel()
            self.assertFalse(first.warmup())
            second = self.models.editor(self.path)
            release.set()
            self.assertTrue(second.warmup())
            load.assert_called_once_with(self.path)

    def test_failed_speech_preload_skips_editor(self):
        with patch("lad.warm.Engine", side_effect=OSError()) as speech, patch("lad.warm.Qwen") as load:
            self.models.prepare_speech()
            first = self.models.editor(self.path)
            self.assertFalse(first.warmup())
            with self.assertRaises(RuntimeError):
                self.models.speech()
            self.assertEqual(2, speech.call_count)
            load.assert_not_called()

    def test_editor_reload_waits_for_previous_native_load_to_finish(self):
        first, second = _Editor(), _Editor()
        first.cancel = Mock()  # Simulate a native load which cannot stop immediately.
        second.loaded.set()
        with patch("lad.warm.Qwen", side_effect=[first, second]):
            self.models.prepare_editor(self.path)
            self.assertTrue(first.loading.wait(2))
            self.models.clear()
            new = self.models.editor(self.path)
            self.assertFalse(second.loading.wait(0.1))
            first.loaded.set()
            self.assertTrue(new.warmup())
            self.assertTrue(first.closed.is_set())

    def test_nonblocking_preload_and_normal_close_keep_one_worker(self):
        model = _Editor()
        with patch("lad.warm.Qwen", return_value=model) as load:
            self.models.prepare_editor(self.path)
            first = self.models.editor(self.path)
            self.assertTrue(model.loading.wait(2))
            self.assertFalse(model.loaded.is_set())
            model.loaded.set()
            self.assertTrue(first.warmup())
            self.assertEqual("-", first.generate("first", 48))
            first.close()
            second = self.models.editor(self.path)
            first.cancel()
            self.assertFalse(first.warmup())
            self.assertFalse(model.cancelled.is_set())
            self.assertEqual("-", second.generate("second", 48))
            second.close()
            load.assert_called_once_with(self.path)
            self.models.clear()
            self.assertTrue(model.closed.wait(2))

    def test_cancel_during_preload_and_late_cancel_after_replacement(self):
        first, second = _Editor(), _Editor()
        with patch("lad.warm.Qwen", side_effect=[first, second]):
            old = self.models.editor(self.path)
            self.assertTrue(first.loading.wait(2))
            new = self.models.editor(Path("different.gguf"))
            self.assertFalse(old.warmup())
            self.assertTrue(first.closed.wait(2))
            old.cancel()
            second.loaded.set()
            self.assertTrue(new.warmup())
            self.assertFalse(second.cancelled.is_set())
            new.cancel()
            self.assertTrue(second.closed.wait(2))

    def test_cancel_during_generation_discards_late_reply_and_allows_retry(self):
        first, second = _Editor(), _Editor()
        first.loaded.set()
        first.reply.clear()
        second.loaded.set()
        with patch("lad.warm.Qwen", side_effect=[first, second]):
            lease = self.models.editor(self.path)
            result = []
            thread = Thread(target=lambda: result.append(lease.generate("test", 48)))
            thread.start()
            self.assertTrue(first.started.wait(2))
            lease.cancel()
            thread.join(2)
            self.assertEqual([""], result)
            self.assertTrue(first.closed.wait(2))
            self.assertTrue(self.models.editor(self.path).warmup())

    def test_failed_model_is_not_kept(self):
        model = Mock()
        model.warmup.side_effect = OSError()
        with patch("lad.warm.Qwen", side_effect=[model, model]) as load:
            first = self.models.editor(self.path)
            self.assertFalse(first.warmup())
            self.assertEqual("", first.generate("test", 48))
            self.assertFalse(self.models.editor(self.path).warmup())
            self.assertEqual(2, load.call_count)

    @unittest.skipUnless(os.environ.get("KLAVDIA_QWEN_TEST_MODEL"), "Local GGUF not configured")
    def test_real_models_two_recordings(self):
        from lad.concise import _PROMPT, _ASSISTANT

        path = Path(os.environ["KLAVDIA_QWEN_TEST_MODEL"])
        self.models.prepare_speech()
        engine = self.models.speech()
        self.models.prepare_editor(path)
        for text in ("Я приду завтра.", "Я как бы хотел уточнить."):
            self.assertIs(engine, self.models.speech())
            self.assertEqual("", engine.finish())
            engine.reset()
            editor = self.models.editor(path)
            self.assertTrue(editor.warmup())
            self.assertTrue(editor.generate(_PROMPT + text + _ASSISTANT, 48))
            editor.close()
        self.models.clear()
        self.assertFalse(editor.warmup())
