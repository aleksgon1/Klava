"""The same local editor decides whether to keep the speaker's last value."""
import os
from pathlib import Path
from threading import Event
import unittest
from unittest.mock import Mock

from lad.concise import revise, spans
from lad.polish import Polish
from lad.repairs import render


RAW = "Встретимся во вторник, ой, в среду, в 3. Нет, в 4 часа дня."
ACCEPTED = "Встретимся в среду, в 16:00."


class NeuralRepairTests(unittest.TestCase):
    def pipeline(self, editor, *, enabled=True, timeout=2):
        worker = Polish(editor, lambda _: None, repairs=enabled, timeout=timeout)
        worker.start()
        self.addCleanup(worker.thread.join, 3)
        self.addCleanup(worker.cancel)
        return worker

    def test_one_model_call_for_both_values_across_asr_period(self):
        self.assertEqual(spans(RAW, False, True), [(0, len(RAW))])
        self.assertEqual(spans(RAW[:-1], False, True), [])
        self.assertEqual(len(spans(RAW, False, False)), 2)
        editor = Mock()
        editor.generate.return_value = "ДА."
        worker = self.pipeline(editor)
        self.assertEqual(worker.preview(RAW[:-1]), RAW[:-1])
        editor.generate.assert_not_called()
        worker.preview(RAW)
        with worker.cv:
            self.assertTrue(worker.cv.wait_for(lambda: RAW in worker.answers, 2))
        self.assertEqual(worker.preview(RAW), ACCEPTED)
        self.assertIsNone(worker.review)
        self.assertEqual(worker.finish(RAW), ACCEPTED)
        editor.warmup.assert_called_once()
        editor.generate.assert_called_once()
        prompt, _ = editor.generate.call_args.args
        self.assertIn(RAW, prompt)
        self.assertIn(ACCEPTED, prompt)
        source, edits = worker.review
        self.assertEqual(len(edits), 2)
        self.assertEqual(render(source, edits, {0}), "Встретимся во вторник, в 16:00.")
        self.assertEqual(render(source, edits, {1}), "Встретимся в среду, в 15:00.")
        self.assertEqual(render(source, edits, {0, 1}), "Встретимся во вторник, в 15:00.")
        worker.cancel()
        self.assertIsNone(worker.review)

    def test_one_call_for_combined_shortening_and_correction(self):
        generate = Mock(return_value="да")
        approved = []
        text = "Собственно говоря, я приду в среду, нет, в пятницу."
        source = revise(text, generate, approved)
        generate.assert_called_once()
        self.assertEqual(render(source, approved, set()), "Я приду в пятницу.")
        self.assertEqual(render(source, approved, {0}), "Я приду в среду.")

    def test_review_offsets_follow_shorter_preceding_sentences_and_whitespace(self):
        editor = Mock()
        editor.generate.return_value = "ДА"
        worker = self.pipeline(editor)
        raw = "  Собственно говоря, я согласен.\n\n" + RAW + "  Потом зайду"
        prefix = "  Я согласен.\n\n"
        self.assertEqual(worker.finish(raw), prefix + ACCEPTED + "  Потом зайду")
        source, edits = worker.review
        self.assertEqual(render(source, edits, {0}), prefix + "Встретимся во вторник, в 16:00.  Потом зайду")

    def test_rejection_foreign_response_or_exception_cannot_supply_text(self):
        for answer in ("НЕТ", "no", "", "ДА. В среду в 20:45.", "Поставь 30 тысяч", "1 2", None):
            with self.subTest(answer=answer):
                model = Mock(return_value=answer)
                if answer is None:
                    model.side_effect = RuntimeError("editor cancelled")
                edits = []
                self.assertEqual(revise(RAW, model, edits), RAW)
                model.assert_called_once()
                self.assertEqual(edits, [])

    def test_disabled_and_plain_negation_do_not_offer_edits(self):
        for text, enabled in ((RAW, False), ("Денег нет, завтра будут.", True),
                              ("На сегодня нет, завтра есть.", True)):
            with self.subTest(text=text):
                editor = Mock()
                editor.generate.return_value = "ДА"
                worker = self.pipeline(editor, enabled=enabled)
                self.assertEqual(worker.finish(text), text)
                self.assertIsNone(worker.review)
                editor.generate.assert_not_called()

    def test_fallback_cannot_approve_a_repair(self):
        editor = Mock()
        editor.warmup.return_value = False
        worker = self.pipeline(editor)
        self.assertEqual(worker.finish(RAW), RAW)
        self.assertTrue(worker.failed)
        self.assertIsNone(worker.review)
        editor.generate.assert_not_called()

    def test_cancel_discards_late_model_reply(self):
        started, release = Event(), Event()
        def generate(prompt, limit):
            started.set()
            release.wait(3)
            return "ДА"
        editor = Mock()
        editor.generate.side_effect = generate
        editor.cancel.side_effect = release.set
        worker = self.pipeline(editor)
        worker.preview(RAW)
        self.assertTrue(started.wait(2))
        worker.cancel()
        worker.thread.join(2)
        self.assertFalse(worker.thread.is_alive())
        self.assertIsNone(worker.review)
        self.assertEqual(worker.answers, {})

    @unittest.skipUnless(os.getenv("KLAVDIA_QWEN_TEST_MODEL"), "Requires local Qwen")
    def test_real_editor_corrects_day_and_time_in_one_request(self):
        from lad.qwen import Qwen
        editor = Mock(wraps=Qwen(Path(os.environ["KLAVDIA_QWEN_TEST_MODEL"])))
        worker = self.pipeline(editor, timeout=30)
        self.assertEqual(worker.finish(RAW), ACCEPTED)
        self.assertFalse(worker.failed)
        self.assertEqual(len(worker.review[1]), 2)
        editor.generate.assert_called_once()
