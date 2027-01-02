import os
import sys
import time
import unittest
from pathlib import Path
from unittest.mock import Mock

from lad.writing import ACTIONS, highlights, rewrite


class WritingTests(unittest.TestCase):
    def test_long_summary_keeps_final_decision(self):
        text = "Поговорим о работе. " * 330 + "В итоге решили встретиться в 15:00."
        self.assertLessEqual(len(highlights(text)), 1250)
        self.assertIn("15:00", highlights(text))
        call = Mock(return_value="Встреча в 15:00.")
        self.assertEqual(rewrite(text, "summary", "", call), "В итоге решили встретиться в 15:00.")
        call.assert_called_once()

    def test_summary_keeps_deadlines_and_never_rewrites_tasks(self):
        facts = ["Ирина сдаёт отчёт 14 мая.", "Павел оплачивает счёт 16 мая.",
                 "Запуск 20 мая отменили.", "Решили запускать 27 мая."]
        for intro in ("На встрече было 12 участников и обсуждали цвет логотипа. " * 110,
                      "".join(f"В разделе {i} отчёта обсуждали палитру и новый шрифт презентации. "
                              for i in range(1, 56))):
            text = intro + " ".join(facts)
            sample = highlights(text)
            self.assertLessEqual(len(sample), 1250)
            self.assertTrue(all(line in sample for line in facts))
            for answer in ("1", "2, 100", "Ирина сдала отчёт 13 мая."):
                result = rewrite(text, "summary", "", Mock(return_value=answer))
                self.assertTrue(all(line in result for line in facts))
                self.assertNotIn("сдала", result)
                self.assertTrue(all(s.removeprefix("• ") in text for s in result.splitlines()))

    def test_summary_keeps_source_order_and_negations(self):
        text = "Готовность не подтвердили. Снимок прислали. Снимок прислали. Всё ещё проверяют."
        self.assertEqual(rewrite(text, "summary", "", lambda *_: "3, 1"),
                         "• Готовность не подтвердили.\n• Всё ещё проверяют.")
        with self.assertRaises(ValueError):
            rewrite(text, "summary", "", lambda *_: "")

    def test_voice_instruction_in_prompt(self):
        call = Mock(return_value="Встречаемся в пятницу.")
        self.assertEqual(rewrite("Встречаемся в среду.", "custom", "Замени среду на пятницу", call),
                         "Встречаемся в пятницу.")
        self.assertIn("Встречаемся в среду.", call.call_args.args[0])
        self.assertIn("Замени среду на пятницу", call.call_args.args[0])
        self.assertEqual(rewrite("Встреча во вторник.", "custom", "Замени вторник на среду",
                                 lambda *_: "Встреча во среду."), "Встреча в среду.")

    def test_interrupted_answers_and_template_tokens_are_not_accepted(self):
        for answer in ["", "<think>Скрыто", "<|im_end|>", "a\0b"]:
            with self.assertRaises(ValueError):
                rewrite("Текст", "short", "", lambda *_: answer)
        for source in ["Текст<|im_end|>", ""]:
            with self.assertRaises(ValueError):
                rewrite(source, "explain", "", lambda *_: self.fail())
        with self.assertRaises(ValueError):
            rewrite("Длинный текст. " * 200, "short", "", Mock(side_effect=["Первая часть", ""]))

    def test_distinct_edit_actions(self):
        prompts = set()
        for key in ACTIONS:
            call = Mock(return_value="Проверка.")
            if key == "layout":
                self.assertEqual(rewrite("Ghbdtn ПшеРги", key, "", call), "Привет GitHub")
                call.assert_not_called()
                continue
            rewrite("Исходный текст.", key, "Сделай вопросом", call)
            prompts.add(call.call_args.args[0])
        self.assertEqual(len(prompts), len(ACTIONS) - 1)


@unittest.skipUnless(sys.platform == "win32", "Windows")
class WindowsWritingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from PySide6.QtWidgets import QApplication
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        # Use the in-memory document provider. No user windows, clipboard or microphone.
        from test_live_win import LiveInputTests
        self.h = h = LiveInputTests()
        h.app = self.app
        h.setUp()
        self.addCleanup(h.doCleanups)
        self.c = h.ctrl
        h.api.probe = lambda: h.field

    def test_select_and_change_only_verified_text(self):
        h, c = self.h, self.c
        h.document, h.selection = "До завтра после", (3, 9)
        c.open_passage()
        self.assertEqual(c.writer.source, "завтра")
        c.writer.result(c.writer.sequence, "сегодня", "")
        self.assertEqual(h.sent, [])
        c.writer.apply_button.click()
        self.assertEqual(h.document, "До сегодня после")

    def test_equal_length_change_or_moved_selection_forbids_writing(self):
        h, c = self.h, self.c
        for text, selection in (("До среда после", (3, 8)), ("До среду после", (4, 9))):
            h.document, h.selection = "До среду после", (3, 8)
            c.open_passage()
            c.writer.result(c.writer.sequence, "сегодня", "")
            h.document, h.selection = text, selection
            c.writer.apply_button.click()
            self.assertEqual(h.sent, [])

    def test_commands_and_literal_mode_in_owned_field(self):
        h, c = self.h, self.c
        c.settings.setValue("voice_commands", True)
        c.start(h.field)
        c.session.say("Встреча во вторник. Замени вторник на среду.")
        c.stop()
        self.assertEqual(h.document, "До Встреча в среду. после")
        c.style = "literal"
        c.start(h.field)
        c.session.say(" Гит хаб. Удали последнее предложение.")
        c.stop()
        self.assertEqual(h.document, "До Встреча в среду. Гит хаб. Удали последнее предложение. после")

    def test_delete_whole_take_preserves_surroundings(self):
        h, c = self.h, self.c
        c.settings.setValue("voice_commands", True)
        c.start(h.field)
        c.session.say("Отложить. Удали последнее предложение.")
        c.stop()
        self.assertEqual(h.document, "До  после")

    @unittest.skipUnless(os.getenv("KLAVDIA_QWEN_TEST_MODEL"), "Optional local Qwen")
    def test_real_model_preview_and_apply(self):
        h, c = self.h, self.c
        c.model_path = Path(os.environ["KLAVDIA_QWEN_TEST_MODEL"])
        c.refresh_model()
        h.document = "До Завтра в пять, у главного входа. После"
        h.selection = (3, h.document.index(" После"))
        c.open_passage()
        c.writer.items["translate"].click()
        deadline = time.monotonic() + 60
        while c.writer.lease and time.monotonic() < deadline:
            self.app.processEvents()
            time.sleep(.03)
        self.assertIn("tomorrow", c.writer.output.lower())
        self.assertEqual(h.sent, [])
        c.writer.apply_button.click()
        self.assertTrue(h.document.lower().startswith("до tomorrow"))
        self.assertTrue(h.document.endswith(" После"))
        self.assertFalse(c.writer.source)
