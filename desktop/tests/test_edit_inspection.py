import sys
import time
import unittest
from unittest.mock import Mock

from lad.edit_inspection import EditInspection
from lad.writing import rewrite, summary_sources


SOURCE = "Ну, встретимся, наверное, около восьми у входа."
SHORT = "Встретимся в восемь у входа."
RECORD = ("📝 Решили отправить письмо.\r\nОтправим договор 16 мая.\r\n\r\nПлан отменили.\n"
          "Ждём ответа. Отправим договор 16 мая. Если юрист согласует.\n"
          "Комментарий: Отправим договор 16 мая.")


class EditInspectionTests(unittest.TestCase):
    def test_independent_qualifiers(self):
        edits = EditInspection(SOURCE, SHORT)
        self.assertEqual(len(edits.changes), 3)
        self.assertEqual(edits.render(0)[0], SHORT)
        edits.toggle(2)
        self.assertEqual(edits.render(2)[0], "Встретимся около восьми у входа.")
        edits.toggle(1)
        value, start, end = edits.render(2)
        self.assertEqual(value, "Встретимся, наверное, около восьми у входа.")
        self.assertEqual(value[start:end].strip(), "около восьми")
        edits.toggle(0)
        self.assertEqual(edits.render(0)[0], SOURCE)

    def test_exact_round_trip(self):
        for original, proposed in [
            ("  Привет, 🙂 мир!\r\nПривет.", "Привет, мир! Привет!"),
            ("Тут нет. Тут нет.", "Тут нет. Здесь есть."),
            ("Решено!", "Решено, пожалуй!"),
            ("Отчёт №1: 👍🏽", "Отчёт №1: ✅"),
            ("Привет мир!", "Я сказал привет, мир!"),
            ("A " * 2500, "B " * 2500),
        ]:
            edits = EditInspection(original, proposed)
            self.assertEqual(edits.render(0)[0], proposed)
            for i in range(len(edits.changes)):
                edits.toggle(i)
            self.assertEqual(edits.render(0)[0], original)

    def test_pins_retained_duplicate_not_a_substring(self):
        result = rewrite(RECORD, "summary", "", lambda *_: "1")
        refs = summary_sources(RECORD, result)
        self.assertEqual([RECORD[r.start:r.end] for r in refs],
                         [s.removeprefix("• ") for s in result.splitlines()])
        ref, = [r for r in refs if RECORD[r.start:r.end] == "Отправим договор 16 мая."]
        self.assertEqual(ref.start, RECORD.index("Отправим", RECORD.index("Ждём")))
        self.assertEqual(ref.paragraph, 4)
        self.assertTrue(RECORD[ref.end:].startswith(" Если юрист"))
        self.assertEqual(summary_sources(RECORD, "Отправим договор 20 мая."), [])
        self.assertEqual(summary_sources("• Пример.", "• Пример.")[0].start, 0)


@unittest.skipUnless(sys.platform == "win32", "Windows")
class InspectionPanelTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from PySide6.QtWidgets import QApplication
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        from PySide6.QtCore import QPoint
        from lad.writing_ui import WritingPanel
        self.point = QPoint(25, 25)
        self.owner = Mock(session=None)
        self.owner.window.keys.isChecked.return_value = False
        self.owner.valid_size.return_value = False
        self.write, self.valid = Mock(), Mock(return_value=True)
        self.panel = WritingPanel(self.owner)
        self.addCleanup(self.panel.deleteLater)
        self.addCleanup(self.panel.dismiss)

    def test_navigation_preserves_document_and_refreshes_after_clear(self):
        view = self.panel.preview
        text = "🙂 Карта\r\nЗавтра"
        view.mark(text, 2, 7)
        revision = view.document().revision()
        view.mark(text, 9, len(text))
        self.assertEqual(view.document().revision(), revision)
        highlight, = view.extraSelections()
        self.assertEqual(highlight.cursor.selectedText(), "Завтра")
        view.clear()
        view.mark(text, 2, 7)
        highlight, = view.extraSelections()
        self.assertEqual(highlight.cursor.selectedText(), "Карта")

    def test_only_apply_writes_mixed_result(self):
        panel = self.panel
        panel.present(SOURCE, self.point, self.valid, self.write)
        panel.result(panel.sequence, SHORT, "")
        panel.next.click()
        panel.next.click()
        panel.restore.click()
        self.assertEqual(panel.output, "Встретимся около восьми у входа.")
        self.write.assert_not_called()
        panel.apply_button.click()
        self.write.assert_called_once_with("Встретимся около восьми у входа.")
        self.assertFalse(panel.original.toPlainText())
        self.assertIsNone(panel.inspection)

    def test_layout_without_model_can_restore_one_word(self):
        panel = self.panel
        panel.present("Ghbdtn\tПшеРги!", self.point, self.valid, self.write)
        panel.items["layout"].click()
        stop = time.monotonic() + 10
        while not panel.output and time.monotonic() < stop:
            self.app.processEvents()
            time.sleep(.01)
        self.owner.models.editor.assert_not_called()
        self.assertEqual(panel.output, "Привет\tGitHub!")
        panel.restore.click()
        self.assertEqual(panel.output, "Ghbdtn\tGitHub!")
        self.valid.return_value = False
        panel.apply_button.click()
        self.write.assert_not_called()

    def test_summary_click_marks_original_unicode_range(self):
        from PySide6.QtCore import Qt
        from PySide6.QtGui import QTextCursor
        from PySide6.QtTest import QTest
        panel = self.panel
        panel.present(RECORD, self.point, self.valid, self.write)
        panel.action = "summary"
        result = rewrite(RECORD, "summary", "", lambda *_: "1")
        panel.result(panel.sequence, result, "")
        self.app.processEvents()
        index = next(i for i, line in enumerate(result.splitlines())
                     if line == "• Отправим договор 16 мая.")
        cursor = QTextCursor(panel.preview.document().findBlockByNumber(index))
        QTest.mouseClick(panel.preview.viewport(), Qt.LeftButton, pos=panel.preview.cursorRect(cursor).center())
        self.assertTrue(panel.source_open)
        self.assertIn("Абзац 4", panel.title.text())
        selection, = panel.preview.extraSelections()
        self.assertEqual(selection.cursor.selectedText(), "Отправим договор 16 мая.")
        self.assertFalse(panel.apply_button.isEnabled())
        panel.back.click()
        self.assertEqual(panel.preview.toPlainText(), result)
        self.write.assert_not_called()
        panel.apply_button.click()
        self.write.assert_called_once_with(result)
        self.assertEqual(panel.refs, [])
