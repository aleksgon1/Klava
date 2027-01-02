"""A local round trip with synthetic vocabulary and a temporary settings file."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from PySide6.QtCore import QSettings, Qt
from PySide6.QtWidgets import QApplication, QFileDialog

from lad.dictionary import DictionaryDialog, WordTransferDialog
from lad.personal import Personal
from lad.word_file import MAX_BYTES, MAX_WORDS, decode_words, encode_words


class WordFileTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "Klavdia-words.txt"
        self.cfg = QSettings(temp.name + "/test.ini", QSettings.IniFormat)
        self.data = Personal(self.cfg)

    def test_wire_format_matches_android(self):
        words = ["Клавдия", "GigaAM", "Wi-Fi", "O’Brien", "Ёлка"]
        text = "Klavdia-words-v1\t5\nКлавдия\nGigaAM\nWi-Fi\nO’Brien\nЁлка\n"
        self.assertEqual(encode_words(words), text.encode())
        self.assertEqual(decode_words(text.encode()), words)
        self.assertEqual(decode_words(("\ufeff" + text.replace("\n", "\r\n")).encode()), words)

    def test_rejects_truncation_duplicates_and_nonwords(self):
        for value in ["", "две записи", "x@d.ru", "GitНub", "Word123", "../Word", "one\ttwo",
                      "two\nmore", "One-", "a" * 49, "one\u202etwo"]:
            with self.subTest(value=value), self.assertRaises(ValueError):
                decode_words(("Klavdia-words-v1\t1\n" + value + "\n").encode())
        for blob in [b"one\n", b"Klavdia-words-v1\t1\n\xff\n", b"Klavdia-words-v1\t2\none\n",
                     b"Klavdia-words-v1\t2\nWord\nword\n", b"a" * (MAX_BYTES + 1)]:
            with self.assertRaises(ValueError):
                decode_words(blob)

    def test_automatic_and_unattributed_legacy_records_stay_local(self):
        self.cfg.setValue(Personal.KEY, json.dumps({"rules": [["legacy", "Legacy", 2]]}))
        data = Personal(self.cfg)
        data.configure(True, True)
        data.learn("история")
        data.touch("я", .1, .1)
        data.observe("омск", "Омск")
        data.observe("омск", "Омск")
        data.add("гит хаб", "GitHub")
        data.add("слово", "Слово")
        stored = Personal(self.cfg)
        self.assertEqual(stored.exportable(), ["Слово"])
        self.assertEqual(stored.apply("омск legacy гит хаб слово"), "Омск Legacy GitHub Слово")
        stored.forget("слово", True)
        self.assertEqual(Personal(self.cfg).exportable(), [])

    def test_conflicts_are_opt_in_and_approved_spelling_survives_reload(self):
        self.data.add("Devops", "Devops")
        self.data.add("GitHub", "GitHub")
        self.data.add("Клавдия", "Клава")
        parent = DictionaryDialog(self.data, None)
        self.addCleanup(parent.close)
        preview = WordTransferDialog(parent, ["Клавдия", "DevOps", "GitHub", "Город"], True)
        self.assertEqual(preview.items.count(), 3)
        self.assertEqual(preview.selected(), ["Город"])
        self.assertIn("Клава", preview.items.item(0).text())
        preview.items.item(1).setCheckState(Qt.Checked)
        self.data.import_words(preview.selected(), preview.previous)
        stored = Personal(self.cfg)
        self.assertEqual(stored.apply("devops город клавдия"), "DevOps Город Клава")
        self.assertEqual(stored.words_for_swipe()["devops"][0], "DevOps")
        self.assertEqual(stored.apply("user@devops.ru"), "user@devops.ru")
        self.assertEqual(stored.exportable(), ["DevOps", "GitHub", "Город"])
        again = WordTransferDialog(parent, stored.exportable(), True)
        self.assertFalse(again.confirm.isEnabled())

    def test_user_selected_file_export_cancel_and_import(self):
        self.data.add("Город", "Город")
        self.data.add("Клавдия", "Клавдия")
        dialog = DictionaryDialog(self.data, None)
        self.addCleanup(dialog.close)

        def select_one(preview):
            preview.items.item(0).setCheckState(Qt.Unchecked)
            return 1
        with patch.object(QFileDialog, "getSaveFileName", return_value=(str(self.path), "")), \
                patch.object(WordTransferDialog, "exec", select_one):
            dialog.export_words()
        self.assertEqual(decode_words(self.path.read_bytes()), ["Клавдия"])
        self.data.clear()
        with patch.object(QFileDialog, "getOpenFileName", return_value=(str(self.path), "")), \
                patch.object(WordTransferDialog, "exec", side_effect=[0, 1]):
            dialog.import_words()
            self.assertFalse(self.data.rules)
            dialog.import_words()
            self.assertEqual(self.data.exportable(), ["Клавдия"])

    def test_stale_preview_rejects_whole_batch(self):
        self.data.add("город", "Город")
        with self.assertRaises(ValueError):
            self.data.import_words(["Клавдия", "город"], {"клавдия": None, "город": None})
        self.assertEqual(Personal(self.cfg).exportable(), ["Город"])

    def test_manual_capacity_does_not_evict_corrections(self):
        self.data.add("город", "Городок")
        words = ["Term" + chr(97 + n // 676) + chr(97 + (n // 26) % 26) + chr(97 + n % 26)
                 for n in range(MAX_WORDS)]
        self.data.import_words(words, {w.lower(): None for w in words})
        stored = Personal(self.cfg)
        self.assertEqual(len(stored.exportable()), MAX_WORDS)
        self.assertEqual(stored.apply("город termaaa"), "Городок Termaaa")
        with self.assertRaises(ValueError):
            stored.add("Ещё", "Ещё")
        stored.add("тест", "Тестовый")
        self.assertEqual(stored.apply("тест"), "Тестовый")
