"""Virtual input, stock local models and synthetic words only."""
import tempfile
import sys
import unittest
from unittest.mock import Mock

from PySide6.QtCore import Qt, QSettings, QPointF
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication, QPlainTextEdit

from lad.assets import PREDICT
from lad.dictionary import DictionaryDialog, EditorLearning
from lad.keyboard import Keyboard
from lad.language import Language
from lad.personal import Personal


class PersonalTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.cfg = QSettings(temp.name + "/personal.ini", QSettings.IniFormat)
        self.p = Personal(self.cfg)
        self.k = Keyboard(PREDICT, self.p)
        self.addCleanup(self.k.close)
        self.out = []
        self.k.typed.connect(self.out.append)

    def tap(self, key):
        QTest.mouseClick(self.k, Qt.LeftButton, pos=self.k._keys[key].center().toPoint())

    def test_dictation_cache_is_session_local_and_observes_live_updates(self):
        self.p.add("гитхаб", "GitHub")
        self.p._replace = Mock(wraps=self.p._replace)
        apply = self.p.for_dictation()
        for _ in range(8):
            self.assertEqual(apply("гитхаб"), "GitHub")
        self.p._replace.assert_called_once_with("гитхаб")
        self.assertEqual(apply("гитхаб здесь"), "GitHub здесь")
        self.assertEqual(self.p.for_dictation()("гитхаб здесь"), "GitHub здесь")
        self.assertEqual(self.p._replace.call_count, 3)
        self.p.configure(False, False)
        self.assertEqual(apply("гитхаб здесь"), "гитхаб здесь")
        self.p.configure(True, False)
        self.assertEqual(apply("гитхаб здесь"), "GitHub здесь")

    def test_dictation_still_publishes_late_editor_changes_when_audio_repeats(self):
        from lad.audio import Session
        self.p.add("гитхаб", "GitHub")
        session = Session()
        session.personalize = self.p.for_dictation()
        session.text = "гитхаб нужен"
        session.polish = Mock()
        session.polish.preview.side_effect = ["GitHub нужен", "Нужен GitHub"]
        output = []
        session.partial.connect(output.append)
        session._preview()
        session._preview()
        self.assertEqual(output, ["GitHub нужен", "Нужен GitHub"])

    def stroke(self, phrase, steps=1):
        points = [self.k._keys[key].center().toPoint() for key in phrase]
        QTest.mousePress(self.k, Qt.LeftButton, pos=points[0])
        for a, b in zip(points, points[1:]):
            for j in range(1, steps+1):
                QTest.mouseMove(self.k, a+(b-a)*(j/steps))
        QTest.mouseRelease(self.k, Qt.LeftButton, pos=points[-1])

    def test_no_automatic_collection_until_enabled(self):
        for _ in range(2):
            self.p.observe("клава", "Клавдия")
            self.p.touch("а", .2, .12)
        self.p.learn("слово")
        self.assertEqual(self.p.words_for_swipe(), {})
        self.assertFalse(self.cfg.contains(Personal.KEY))
        self.p.add("гит хаб", "GitHub")
        self.assertEqual(self.p.apply("Открой гит хаб."), "Открой GitHub.")
        self.p.configure(False, True)
        self.assertEqual(self.p.apply("гит хаб"), "гит хаб")
        self.assertFalse(self.p.words_for_swipe())
        self.p.configure(True, True)
        self.assertEqual(self.p.apply("гит хаб"), "GitHub")

    def test_repeated_correction_and_protected_boundaries(self):
        self.p.configure(True, True)
        self.p.observe("Поехали в Омаск", "Поехали в Омск")
        self.assertEqual(self.p.apply("Омаск"), "Омаск")
        self.p = Personal(self.cfg)
        self.p.observe("Омаск", "Омск")
        self.assertEqual(self.p.apply("Омаск, Омаск!"), "Омск, Омск!")
        for phrase in ["Омаск@city.org", "https://Омаск.ru", "Омаск42", "Омаска", "город-Омаск"]:
            self.assertEqual(self.p.apply(phrase), phrase)
        self.p.observe("12345", "54321")
        self.p.observe("a@example.com", "user@example.com")
        self.assertEqual(len(self.p.rules), 1)
        self.assertNotIn("Поехали", self.cfg.value(Personal.KEY))
        self.p.forget("омаск", True)
        self.assertFalse(Personal(self.cfg).rules)
        self.assertEqual(self.p.apply("Омаск"), "Омаск")

    def test_internal_editor_accepts_manual_corrections_only(self):
        self.p.configure(True, True)
        editor = QPlainTextEdit()
        self.addCleanup(editor.close)
        self.monitor = EditorLearning(editor, self.p, lambda: True)
        editor.setPlainText("do not learn programmatic inserts")
        self.assertFalse(self.p.words)
        for _ in range(2):
            editor.setPlainText("bark")
            editor.selectAll()
            QTest.keyClicks(editor, "bank ")
        QTest.keyClicks(editor, "bark x@bark ")
        self.assertEqual(editor.toPlainText(), "bank bank x@bark ")
        self.assertIn("bank", self.p.words_for_swipe())

    def test_list_search_removal_and_reset(self):
        dialog = DictionaryDialog(self.p, None)
        self.addCleanup(dialog.close)
        dialog.learning.click()
        self.assertTrue(self.p.training)
        dialog.source.setText("вай фай")
        dialog.target.setText("Wi-Fi")
        dialog.add_button.click()
        self.assertEqual(self.p.apply("вай фай"), "Wi-Fi")
        dialog.search.setText("Fi")
        self.assertEqual(dialog.items.count(), 1)
        dialog.items.setCurrentRow(0)
        dialog.remove.click()
        self.assertEqual(self.p.apply("вай фай"), "вай фай")
        self.p.touch("ф", .1, .1)
        self.p.learn("отменить")
        dialog.refresh()
        dialog.clear.click()
        self.assertTrue(self.p.words)
        dialog.clear.click()
        self.assertFalse(self.p.words or self.p.rules or self.p.offsets)

    def test_swipe_picks_new_personal_spelling_and_frequency(self):
        self.p.add("Клавдия", "Клавдия")
        self.stroke("клавдия")
        self.assertEqual(self.k._candidates[0], "Клавдия")
        self.tap(" ")
        self.p.configure(True, True)
        self.p.learn("клавдия")
        a = self.p.words_for_swipe()["клавдия"][1]
        for _ in range(12):
            self.p.learn("клавдия")
        self.assertGreater(self.p.words_for_swipe()["клавдия"][1], a)

    def test_repeated_backspaces_learn_without_global_keyboard_hook(self):
        self.p.configure(True, True)
        self.tap("lang")
        for _ in range(2):
            for ch in "bark":
                self.tap(ch)
            self.tap("BackSpace")
            self.tap("BackSpace")
            for ch in "nk ":
                self.tap(ch)
        self.assertEqual(self.p.apply("Bark"), "Bank")
        self.k.clear_candidates()
        self.assertEqual((self.k._tail, self.k._correcting, self.k._phrase), ("", "", ""))

    def test_rejected_insert_does_not_leave_or_learn_content(self):
        self.p.configure(True, True)
        self.k.typed.connect(lambda _: self.k.reject_input())
        for ch in "привет ":
            self.tap(ch)
        self.assertFalse(self.p.words or self.p.offsets or self.k._tail or self.k._phrase)

    @unittest.skipUnless(sys.platform == "win32", "Windows UI Automation")
    def test_verified_virtual_word_in_external_field(self):
        # The existing fake provider implements native UIA range semantics.
        if __package__:
            from .test_live_win import LiveInputTests
        else:
            from test_live_win import LiveInputTests
        LiveInputTests.setUpClass()
        field = LiveInputTests()
        self.addCleanup(field.doCleanups)
        field.setUp()
        ctrl = field.ctrl
        ctrl.keys_target = field.field
        ctrl.keyboard = self.k
        self.k.typed.connect(ctrl.insert)
        self.p.add("bark", "bank")
        self.tap("lang")
        for key in "bark ":
            self.tap(key)
        self.assertEqual(field.document, "До bank  после")
        self.assertEqual(self.k._tail, "bank ")
        for key in "bark":
            self.tap(key)
        field.selection = (1, 1)
        self.tap(" ")
        self.assertEqual(field.document, "До bank bark после")
        self.assertEqual(field.selection, (1, 1))
        self.assertFalse(self.k._tail)
        for key in "bark ":
            self.tap(key)
        self.assertEqual(field.document, "Дbark о bank bark после")

    def test_offset_changes_neighbor_boundary_after_multiple_taps(self):
        self.p.configure(True, True)
        rect = self.k._keys["а"]
        edge = QPointF(rect.right()+rect.width()*.04, rect.center().y())
        self.assertNotEqual(self.k._hit(edge), "а")
        for _ in range(5):
            self.p.touch("а", .20, 0.)
        self.assertNotEqual(self.k._hit(edge), "а")
        self.p.touch("а", .20, 0.)
        self.assertEqual(self.k._hit(edge), "а")
        self.p.configure(True, False)
        self.assertNotEqual(self.k._hit(edge), "а")

    def test_three_word_context_changes_predictions(self):
        for lang, queries in [
            ("ru", [("как у тебя", "дела"), ("а у тебя", "есть")]),
            ("en", [("how do you", "know"), ("what do you", "think")]),
        ]:
            model = Language(PREDICT / (lang + ".bin"))
            for text, expected in queries:
                probs = model.predict(text)
                self.assertAlmostEqual(probs.sum(), 1.)
                self.assertEqual(model.words[probs.argmax()], expected)
                self.assertGreater(model.relevance(text)(expected), 0)

    def test_single_and_multi_word_continuous_gestures(self):
        self.stroke("привет мир")
        # Both words remain available for correction until Space confirms
        # them in one insertion. No external backspaces are required.
        self.assertEqual(self.out, [])
        self.assertEqual(self.k._pending_gesture(), "привет мир")
        self.assertEqual(self.k._candidates[0], "мир")
        self.tap(" ")
        self.assertEqual(self.out, ["привет мир "])
        self.k.clear_candidates()
        self.stroke("как у тебя дела ", steps=18)
        self.assertEqual(self.out[-1], "как у тебя дела ")
        self.assertFalse(self.k._candidates)
        self.tap("lang")
        self.stroke("please let me know ", steps=12)
        self.assertEqual(self.out[-1], "please let me know ")

    def test_gray_continuation_requires_explicit_tap_or_upward_gesture(self):
        for gesture in (False, True):
            self.k.clear_candidates()
            self.out.clear()
            for ch in "привет ":
                self.tap(ch)
            self.assertEqual("".join(self.out), "привет ")
            self.assertEqual(self.k._phrase, "как дела")
            if gesture:
                self.stroke(" т")
            else:
                QTest.mouseClick(self.k, Qt.LeftButton, pos=self.k._phrase_rect().center().toPoint())
            self.assertEqual("".join(self.out), "привет как дела ")
