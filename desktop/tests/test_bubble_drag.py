"""Exercise the floating microphone without audio, a tray or OS input."""
import tempfile
import unittest
from pathlib import Path

from PySide6.QtCore import QPoint, QRect, QSettings, Qt
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication

from lad.ui import Bubble


class BubbleDragTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = str(Path(temp.name) / "settings.ini")
        self.settings = QSettings(self.path, QSettings.IniFormat)
        self.area = self.app.primaryScreen().availableGeometry()
        self.anchor = self.area.topLeft() + QPoint(30, 35)
        self.b = self.bubble()
        self.clicks = []
        self.b.mic.clicked.connect(lambda: self.clicks.append("mic"))
        self.b.abort.clicked.connect(lambda: self.clicks.append("abort"))

    def bubble(self, draggable=True):
        bubble = Bubble(self.settings, draggable=draggable)
        self.addCleanup(bubble.hide)
        return bubble

    def drag(self, widget, offset):
        center = widget.rect().center()
        QTest.mousePress(widget, Qt.LeftButton, pos=center)
        QTest.mouseMove(widget, center + offset)
        # The widget moved along with the pointer. Release *inside* it.
        QTest.mouseRelease(widget, Qt.LeftButton, pos=center)

    def test_click_tolerates_jitter_and_drag_never_clicks(self):
        b = self.b
        b.show_at(self.anchor)
        self.assertTrue(b.windowFlags() & Qt.WindowDoesNotAcceptFocus)
        self.assertTrue(b.testAttribute(Qt.WA_ShowWithoutActivating))
        self.assertEqual(b.mic.focusPolicy(), Qt.NoFocus)
        origin = b.pos()
        center = b.mic.rect().center()
        QTest.mousePress(b.mic, Qt.LeftButton, pos=center)
        self.assertTrue(b.pointer_down)
        QTest.mouseMove(b.mic, center + QPoint(1, 1))
        QTest.mouseRelease(b.mic, Qt.LeftButton, pos=center)
        self.assertEqual(self.clicks, ["mic"])
        self.assertEqual(self.settings.allKeys(), [])
        delta = QPoint(87, 64)
        self.drag(b.mic, delta)
        self.assertEqual(b.pos(), origin + delta)
        self.assertFalse(b.pointer_down)
        self.assertFalse(b.mic.isDown())
        self.assertEqual(self.clicks, ["mic"])
        QTest.mouseClick(b.mic, Qt.LeftButton)
        self.assertEqual(self.clicks, ["mic", "mic"])

    def test_pin_survives_new_target_and_restart_until_right_click(self):
        b = self.b
        b.show_at(self.anchor)
        self.drag(b.mic, QPoint(140, 60))
        pinned = b.pos()
        b.hide()
        b.show_at(self.anchor + QPoint(20, 70), True)
        self.assertEqual(b.pos(), pinned)
        b.hide()
        self.settings.sync()
        self.settings = QSettings(self.path, QSettings.IniFormat)
        reopened = self.bubble()
        other = self.anchor + QPoint(30, 60)
        reopened.show_at(other)
        self.assertEqual(reopened.pos(), pinned)
        QTest.mouseClick(reopened.mic, Qt.RightButton)
        self.assertEqual(self.settings.allKeys(), [])
        self.assertEqual(reopened.pos(), other + QPoint(8, 10))
        self.assertFalse(reopened.pointer_down)

    def test_live_mic_and_status_drag_without_stopping_or_cancelling(self):
        b = self.b
        b.show_at(self.anchor, True)
        b.update_text("Слушаю…")
        start = b.pos()
        self.drag(b.mic, QPoint(50, 50))
        self.drag(b.preview, QPoint(35, 15))
        self.assertEqual(b.pos(), start + QPoint(85, 65))
        self.assertEqual(self.clicks, [])
        self.assertEqual(b.preview.text(), "Слушаю…")
        QTest.mouseClick(b.mic, Qt.LeftButton)
        QTest.mouseClick(b.abort, Qt.LeftButton)
        self.assertEqual(self.clicks, ["mic", "abort"])

    def test_expansion_near_right_edge_preserves_mic_and_stays_on_screen(self):
        b = self.b
        b.show_at(self.anchor)
        near_edge = QPoint(self.area.right() - 54, self.area.bottom() - 55)
        self.drag(b.mic, near_edge - b.pos())
        mic = b.mic.mapToGlobal(QPoint())
        for live in (True, False):
            b.hide()
            b.show_at(self.anchor, live)
            self.app.processEvents()
            self.assertTrue(self.area.contains(b.geometry()))
            self.assertEqual(b.mic.mapToGlobal(QPoint()), mic)
        # A secondary monitor can be above and to the left of the primary.
        region = QRect(-1920, -1080, 1920, 1080)
        self.assertEqual(b._clamp(QPoint(-2000, -1200), region), region.topLeft())
        self.assertEqual(b._clamp(QPoint(0, 0), region), QPoint(-b.width(), -b.height()))

    def test_missing_display_and_interrupted_press(self):
        self.settings.setValue("mic_position", QPoint(-100000, 90000))
        b = self.bubble()
        b.show_at(self.anchor)
        self.assertTrue(self.area.contains(b.geometry()))
        QTest.mousePress(b.mic, Qt.LeftButton)
        b.hide()
        self.assertFalse(b.pointer_down)
        self.assertFalse(b.mic.isDown())
        QTest.mouseRelease(b.mic, Qt.LeftButton)

    def test_other_platforms_ignore_pin_and_keep_the_preview(self):
        self.settings.setValue("mic_position", QPoint(200, 220))
        b = self.bubble(draggable=False)
        b.show_at(self.anchor, True)
        b.update_text("Первая фраза")
        self.assertEqual(b.preview.text(), "Первая фраза")
        self.assertEqual(b.pos(), self.anchor + QPoint(8, 10))
        self.assertEqual(b.mic.toolTip(), "Завершить и вставить")
        QTest.mouseClick(b.mic, Qt.RightButton)
        self.assertEqual(self.settings.value("mic_position"), QPoint(200, 220))
