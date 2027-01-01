from pathlib import Path
from unittest import TestCase
from unittest.mock import Mock

from lad.concise import revise, spans
from lad.repairs import render
from lad.spoken_tools import format_spoken


class SpokenToolsTests(TestCase):
    def test_shared_desktop_and_android_fixtures(self):
        source = Path(__file__).resolve().parents[2] / "tools/spoken_test.tsv"
        cases = source.read_text(encoding="utf8").splitlines()
        self.assertGreaterEqual(len(cases), 40)
        for line in cases:
            flags, spoken, expected = line.split("\t")
            with self.subTest(spoken=spoken):
                actual = format_spoken(spoken.replace("\\n", "\n"), *[k in flags for k in "ctlp"])
                self.assertEqual(actual, expected.replace("\\n", "\n").replace("<empty>", ""))

    def test_edits_need_one_approval_and_can_be_undone(self):
        for raw, expected in (
                ("Отправь Саше, ой, Маше фотографии.", "Отправь Маше фотографии."),
                ("Купи красную, нет, синюю футболку.", "Купи синюю футболку."),
                ("Купи красную. Нет, синюю футболку.", "Купи синюю футболку."),
                ("Я хотел сказать, что… хотя давай по-другому, когда ты приедешь?", "Когда ты приедешь?"),
                ("Я хотел сказать, что. Хотя давай по-другому. Когда ты приедешь?", "Когда ты приедешь?")):
            with self.subTest(raw=raw):
                self.assertEqual(spans(raw, True, True), [(0, len(raw))])
                approved = []
                answer = Mock(return_value="ДА")
                base = revise(raw, answer, approved)
                answer.assert_called_once()
                self.assertIn(expected, answer.call_args[0][0])
                self.assertEqual(render(base, approved, set()), expected)
                self.assertEqual(base, raw)
                approved.clear()
                self.assertEqual(revise(raw, lambda *_: "НЕТ", approved), raw)
                self.assertEqual(approved, [])
