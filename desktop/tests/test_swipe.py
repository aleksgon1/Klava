"""Real model and virtual key events with no external input injection."""

from pathlib import Path
import tempfile
import unittest

from PySide6.QtCore import Qt
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication

from lad.assets import PREDICT
from lad.keyboard import Keyboard
from lad.swipe import SwipeNet


class SwipeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        self.keyboard = Keyboard(PREDICT)
        self.output = []
        self.keyboard.typed.connect(self.output.append)
        self.keyboard.special.connect(self.output.append)
        self.addCleanup(self.keyboard.close)

    def pos(self, key):
        return self.keyboard._keys[key].center().toPoint()

    def tap(self, key):
        QTest.mouseClick(self.keyboard, Qt.MouseButton.LeftButton, pos=self.pos(key))

    def swipe(self, word):
        QTest.mousePress(self.keyboard, Qt.MouseButton.LeftButton, pos=self.pos(word[0]))
        for letter in word[1:]:
            QTest.mouseMove(self.keyboard, self.pos(letter))
        QTest.mouseRelease(self.keyboard, Qt.MouseButton.LeftButton, pos=self.pos(word[-1]))

    def test_focus_and_direct_entry(self):
        k = self.keyboard
        self.assertTrue(k.windowFlags() & Qt.WindowType.WindowDoesNotAcceptFocus)
        self.assertTrue(k.testAttribute(Qt.WidgetAttribute.WA_ShowWithoutActivating))
        for key in ("shift", "я", "ё", "1", "lang", "a", "mode", "@", "Tab", "Return"):
            self.tap(key)
        self.assertEqual(self.output, ["Я", "ё", "1", "a", "@", "Tab", "Return"])

    def test_continuous_and_punctuation(self):
        self.tap("shift")
        self.swipe("привет")
        self.assertEqual(self.output, [])
        self.assertEqual(self.keyboard._candidates[0], "Привет")
        self.swipe("мир")
        self.tap(".")
        self.assertEqual(self.output, ["Привет ", "мир."])

    def test_english_repeated_letter_and_alternative(self):
        self.tap("lang")
        self.swipe("hello")
        self.tap(" ")
        self.assertEqual(self.output, ["hello "])
        self.swipe("keyboard")
        choices = list(self.keyboard._candidates)
        self.assertEqual(choices[0], "keyboard")
        self.assertEqual(len(set(choices)), 3)
        QTest.mouseClick(self.keyboard, Qt.MouseButton.LeftButton,
                         pos=self.keyboard._candidate_rect(1).center().toPoint())
        self.assertEqual(self.output[-1], choices[1] + " ")

    def test_focus_change_and_delete_do_not_remove_external_text(self):
        self.swipe("диктовка")
        self.assertEqual(self.keyboard._candidates[0], "диктовка")
        self.tap("BackSpace")
        self.assertFalse(self.keyboard._candidates)
        self.swipe("ёжик")
        self.assertEqual(self.keyboard._candidates[0], "ёжик")
        self.keyboard.clear_candidates()
        self.tap("я")
        self.assertEqual(self.output, ["я"])

    def test_invalid_trace_and_invalid_model(self):
        self.swipe("привет")
        model = self.keyboard._decoders["ru"]
        for trace in ([], [(0, 0)], [(0, 0)] * 10, [(0, 1), (0, float("nan"))]):
            self.assertEqual(model.decode(trace, {}), [])
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "swipe.bin"
            path.write_bytes((PREDICT / "swipe.bin").read_bytes()[:-4])
            with self.assertRaises(ValueError):
                SwipeNet(path)
