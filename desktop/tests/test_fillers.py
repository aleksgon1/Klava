"""Desktop and Android cleanup share the same Russian speech examples."""
from pathlib import Path
import unittest

from lad.fillers import clean_dictation


class FillerTests(unittest.TestCase):
    def test_shared_cases(self):
        source = Path(__file__).resolve().parents[2] / "tools/fillers_test.tsv"
        cases = source.read_text(encoding="utf-8").splitlines()
        self.assertTrue(cases)
        for line, case in enumerate(cases, 1):
            with self.subTest(line=line):
                speech, expected = case.split("\t")
                self.assertEqual(clean_dictation(speech), expected)

    def test_line_breaks_indentation_and_sentence_punctuation(self):
        speech = ("  Эм, мы поедем?!  Ну, завтра я позвоню…\r\n"
                  "\tЯ, э-э, думаю, что всё хорошо.\n\n"
                  "Ну, я хотел спросить\rВ общем, мы готовы!  \n")
        expected = ("  Мы поедем?!  Завтра я позвоню…\r\n"
                    "\tЯ думаю, что всё хорошо.\n\n"
                    "Я хотел спросить\rМы готовы!  \n")
        self.assertEqual(clean_dictation(speech), expected)

    def test_language_and_metalinguistic_guards_are_per_sentence(self):
        speech = "Well, um, I am ready.\nПовтори э-э ещё раз. Эм, я приду.\nЭм, OK."
        expected = "Well, um, I am ready.\nПовтори э-э ещё раз. Я приду.\nЭм, OK."
        self.assertEqual(clean_dictation(speech), expected)

    def test_code_on_one_line_protects_the_entire_dictation(self):
        for command in ("GIT status", "python3 -V", "select * from data", "run(x)",
                        "import sys", "x++", "cmd --help", "$ make", "echo data"):
            with self.subTest(command=command):
                speech = f"Ну, я хочу проверить.\r\n{command}\nЭм, всё готово."
                self.assertEqual(clean_dictation(speech), speech)

    def test_combining_marks_are_part_of_the_original_word(self):
        self.assertEqual(clean_dictation("Ну, я, э‑э, хочу́ пое́хать."), "Я хочу́ пое́хать.")
        self.assertEqual(clean_dictation("Я, э́м, хочу́ пое́хать."), "Я, э́м, хочу́ пое́хать.")
