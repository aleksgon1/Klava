"""Session ordering, cancellation, fallback and stale recognition guards."""
import os
import unittest
from pathlib import Path
from threading import Event
from time import monotonic, sleep

from lad.polish import Polish


class Model:
    def __init__(self):
        self.loading = Event()
        self.loaded = Event()
        self.running = Event()
        self.allow = Event()
        self.cancelled = Event()
        self.closed = Event()
        self.prompts = []
        self.available = True

    def warmup(self):
        self.loading.set()
        return self.loaded.wait(3) and self.available

    def generate(self, prompt, limit):
        self.prompts.append(prompt)
        self.running.set()
        self.allow.wait(3)
        return "ДА"

    def cancel(self):
        self.cancelled.set()
        self.loaded.set()
        self.allow.set()

    def close(self):
        self.closed.set()


class PipelineTests(unittest.TestCase):
    def setUp(self):
        self.model = Model()
        self.events = []
        self.worker = Polish(self.model, self.events.append, timeout=2)
        self.addCleanup(self.worker.cancel)
        self.worker.start()
        self.assertTrue(self.model.loading.wait(2))

    def until(self, check):
        limit = monotonic() + 2
        while not check() and monotonic() < limit:
            sleep(0.005)
        self.assertTrue(check())

    def test_while_loading_show_raw_then_update_during_pause_and_flush_tail_once(self):
        first = "Собственно говоря, я не могу в 15:30."
        partial = first + " Я как бы хотел"
        self.assertEqual(partial, self.worker.preview(partial))
        self.assertEqual([], self.model.prompts)
        self.model.loaded.set()
        self.assertTrue(self.model.running.wait(2))
        self.assertNotIn("хотел", self.model.prompts[0])
        self.model.allow.set()
        self.until(lambda: self.worker.preview(partial) == "Я не могу в 15:30. Я как бы хотел")
        self.assertEqual("Я не могу в 15:30. Я хотел узнать",
                         self.worker.finish(partial + " узнать"))
        self.assertEqual(2, len(self.model.prompts))
        self.worker.close()
        self.assertTrue(self.model.closed.wait(2))
        self.assertFalse(self.model.cancelled.is_set())

    def test_changed_hypothesis_ignores_late_reply(self):
        self.model.loaded.set()
        self.worker.preview("Я как бы хотел уйти.")
        self.assertTrue(self.model.running.wait(2))
        current = "Собственно говоря, я не хотел уйти."
        self.assertEqual(current, self.worker.preview(current))
        self.model.allow.set()
        self.assertEqual("Я не хотел уйти.", self.worker.finish(current))
        self.assertEqual(2, len(self.model.prompts))

    def test_cancel_during_load(self):
        self.worker.preview("Я хотел спросить.")
        self.worker.cancel()
        self.assertTrue(self.model.closed.wait(2))
        self.assertTrue(self.model.cancelled.is_set())
        self.assertEqual([], self.model.prompts)
        self.assertEqual("", self.worker.source)

    def test_cancel_interrupts_generation(self):
        self.model.loaded.set()
        self.worker.preview("Я как бы хотел спросить.")
        self.assertTrue(self.model.running.wait(2))
        self.worker.cancel()
        self.assertTrue(self.model.closed.wait(2))
        self.assertEqual({}, self.worker.answers)

    def test_warmup_failure_preserves_speech(self):
        self.model.available = False
        self.model.loaded.set()
        self.assertEqual("Я хотел спросить", self.worker.finish("Ну, я хотел спросить"))
        self.assertTrue(self.worker.failed)

    def test_timeout_keeps_speech_and_interrupts_worker(self):
        self.worker.timeout = 0.025
        self.assertEqual("Я не буду", self.worker.finish("Я не буду"))
        self.assertTrue(self.worker.failed)
        self.worker.close()
        self.assertTrue(self.model.closed.wait(2))
        self.assertTrue(self.model.cancelled.is_set())

    @unittest.skipUnless(os.getenv("KLAVDIA_QWEN_TEST_MODEL"), "Requires local Qwen")
    def test_live_model_can_shorten_real_russian_sentence(self):
        from lad.qwen import Qwen
        model = Qwen(Path(os.environ["KLAVDIA_QWEN_TEST_MODEL"]))
        pipeline = Polish(model, self.events.append, timeout=25)
        self.addCleanup(pipeline.cancel)
        pipeline.start()
        phrase = "Собственно говоря, я не могу в 15:30."
        pipeline.preview(phrase)
        self.assertEqual("Я не могу в 15:30.", pipeline.finish(phrase))
        self.assertFalse(pipeline.failed)
