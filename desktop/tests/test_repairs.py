"""Android and Windows replay the same spoken corrections and safety cases."""
from pathlib import Path
import unittest

from lad.repairs import Repair, find_repairs, render


class RepairsTests(unittest.TestCase):
    def test_shared_corpus(self):
        source = Path(__file__).resolve().parents[2] / "tools/repairs_test.tsv"
        cases = source.read_text(encoding="utf8").splitlines()
        self.assertGreaterEqual(len(cases), 90)
        for number, case in enumerate(cases, 1):
            with self.subTest(line=number):
                raw, accepted, reverted, count = case.split("\t")
                edits = find_repairs(raw)
                self.assertEqual(len(edits), int(count))
                self.assertEqual(render(raw, edits, set()), accepted)
                self.assertEqual(render(raw, edits, set(range(len(edits)))), reverted)
                cursor = 0
                for edit in edits:
                    self.assertLessEqual(cursor, edit.start)
                    self.assertLess(edit.start, edit.end)
                    self.assertLessEqual(edit.end, len(raw))
                    self.assertNotEqual(edit.before, edit.after)
                    cursor = edit.end

    def test_independent_choices_do_not_shift_offsets(self):
        text = "Встретимся во вторник, ой, в среду, в три… нет, в четыре часа дня."
        edits = find_repairs(text)
        self.assertEqual(len(edits), 2)
        self.assertEqual(text[edits[0].start:edits[0].end], "во вторник, ой, в среду")
        self.assertEqual(text[edits[1].start:edits[1].end], "в три… нет, в четыре часа дня")
        self.assertEqual(render(text, edits, {0}), "Встретимся во вторник, в 16:00.")
        self.assertEqual(render(text, edits, {1}), "Встретимся в среду, в 15:00.")
        self.assertEqual(render(text, edits, {0, 1}), "Встретимся во вторник, в 15:00.")
        self.assertEqual(render(text, edits, set()), "Встретимся в среду, в 16:00.")

    def test_punctuation_from_streaming_decoder(self):
        raw = "Встретимся во вторник, ой, в среду, в 3. Нет, в 4 часа дня."
        self.assertEqual(render(raw, find_repairs(raw), set()), "Встретимся в среду, в 16:00.")
        question = "Встретимся во вторник. Ой, в среду, в 3? Нет, в 4 часа дня."
        self.assertEqual(render(question, find_repairs(question), set()),
                         "Встретимся в среду, в 3? Нет, в 4 часа дня.")

    def test_surrounding_text_is_kept_verbatim(self):
        raw = "📆\t  Завтра,\tнет, сегодня.  \r\nДальше текст."
        start = raw.index("Завтра")
        end = raw.index(".")
        edits = find_repairs(raw)
        self.assertEqual(edits, [Repair(start, end, "Завтра", "Сегодня")])
        self.assertEqual(render(raw, edits, set()), "📆\t  Сегодня.  \r\nДальше текст.")

    def test_do_not_cross_newline_or_change_incomplete_recognition(self):
        for raw in ("", "В четверг, ой", "в 15:30 нет в 16:", "В среду.\nНет, в пятницу.",
                    "В 15:00, нет,\r\nв 15:30.", "Я повторю сейчас только слова.",
                    "В 15:00, нет, в 15:00.", "Сегодня, ой, сегодня."):
            with self.subTest(raw=raw):
                self.assertEqual(find_repairs(raw), [])
