"""Real model and virtual key events with no external input injection."""

from pathlib import Path
import tempfile
import unittest

import numpy as np
from PySide6.QtCore import Qt
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication

from lad.assets import PREDICT
from lad.gesture import Choice, resolve
from lad.keyboard import Keyboard
from lad.swipe import SwipeNet, _features, _sample


class GeometryTest(unittest.TestCase):
    def test_banded_alignment_matches_independent_cell_recurrence(self):
        rng = np.random.default_rng(82)
        # Compare the production anti-diagonal calculation with a literal
        # row-by-row implementation for single and batched candidates.
        for size in (1, 7, 96):
            trace = rng.normal(size=(32, 2)).astype(np.float32)
            paths = rng.normal(size=(size, 32, 2)).astype(np.float32)
            features = _features(trace, np.float32(5), paths, np.ones(size, 'f'), np.ones(size))
            cost = ((trace[:, None, None] - paths.transpose(1, 0, 2)) ** 2).sum(-1)
            dp = np.full((33, 33, size), np.inf, np.float32)
            dp[0, 0] = 0
            for i in range(32):
                for j in range(32):
                    if abs(i - j) > 5:
                        cost[i, j] = np.inf
                        continue
                    turn = np.minimum(dp[i, j + 1], dp[i + 1, j]) + .035
                    dp[i + 1, j + 1] = cost[i, j] + np.minimum(dp[i, j], turn)
            a, b = cost.min(axis=1), cost.min(axis=0)
            expected = np.stack([dp[-1, -1] / 32, a.mean(0), b.mean(0), a.max(0), b.max(0)], axis=1)
            np.testing.assert_array_equal(features[:, 15:20], np.sqrt(expected))

    def test_interpolation_handles_long_and_repeated_segments(self):
        xy = np.zeros((2, 8192, 2), dtype=np.float32)
        xy[0, :, 0] = np.arange(8192)
        xy[1, :, 1] = np.arange(8192) // 2
        distance = xy.sum(axis=2)
        result = _sample(xy, distance, np.asarray([0, .5, 1], np.float32))
        np.testing.assert_array_equal(result[0, :, 0], [0, 4095.5, 8191])
        np.testing.assert_array_equal(result[1, :, 1], [0, 2047.5, 4095])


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

    def test_phrase_looks_ahead_with_the_local_model(self):
        model = self.keyboard._decoder().model

        def decode(tail, gap=.2):
            rows = [[Choice("свет", gap), Choice("счёт", 0)]]
            rows.extend([Choice(word, 0)] for word in tail.split())
            return resolve(rows, "", model)

        self.assertEqual(decode("за ужин")[0], ["счёт", "свет"])
        self.assertEqual(decode("в квартире")[0], ["свет", "счёт"])
        self.assertEqual(decode("за ужин", 8.)[0][0], "свет")
        self.assertEqual(resolve([[Choice("свет", 0)], []], "", model), [])

    def test_mixed_swipe_and_first_word_edit_before_commit(self):
        k = self.keyboard
        self.swipe("открой пшерги завтра")
        self.assertEqual(k._pending_gesture(), "открой GitHub завтра")
        self.assertFalse(self.output)

        def pick(name):
            rect = next(r for key, _, r in k._part_rects() if key == name)
            QTest.mouseClick(k, Qt.LeftButton, pos=rect.center().toPoint())

        pick("part0")
        replacement = k._candidates[1]
        QTest.mouseClick(k, Qt.LeftButton, pos=k._candidate_rect(1).center().toPoint())
        self.assertEqual(k._pending_gesture(), replacement + " GitHub завтра")
        self.assertFalse(self.output)
        pick("accept")
        self.assertEqual(self.output, [replacement + " GitHub завтра "])
        self.assertFalse(k._parts or k._candidates)
        self.tap("lang")
        self.swipe("ghbdtn")
        self.assertEqual(k._candidates[0], "привет")

    def test_phrase_kept_on_next_swipe_but_dropped_on_target_change(self):
        k = self.keyboard
        self.swipe("добрый день")
        self.swipe("друзья")
        self.tap(".")
        self.assertEqual(self.output, ["добрый день ", "друзья."])
        self.swipe("привет мир")
        self.tap("BackSpace")
        self.assertEqual(k._pending_gesture(), "привет")
        k.clear_candidates()
        self.tap("я")
        self.assertEqual(self.output, ["добрый день ", "друзья.", "я"])

    def test_edit_a_long_phrase_on_narrow_keyboard(self):
        k = self.keyboard
        k.setFixedWidth(392)
        k._layout()
        self.swipe("как у тебя дела")
        self.assertEqual(k._pending_gesture(), "как у тебя дела")
        k._activate("previous")
        self.assertEqual(k._part, 1)
        k._activate("next")
        self.assertEqual(k._part, 2)
        self.assertFalse(self.output)
        self.tap(".")
        self.assertEqual(self.output, ["как у тебя дела."])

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
