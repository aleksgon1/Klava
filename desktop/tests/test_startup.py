"""Use the real Qt lock binding. No tray, microphone or existing app state."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import main


class StartupTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.qt = main.QApplication.instance() or main.QApplication(["test", "-platform", "offscreen"])

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name) / "Клавдия"
        self.app = Mock()

    def test_normal_start_excludes_duplicate_and_allows_restart(self):
        def loop():
            self.assertIsNone(main.instance_lock(self.folder))
            return 0

        self.app.exec.side_effect = loop
        with patch.object(main, "Controller") as ctrl:
            for _ in range(2):
                self.assertEqual(main.run(self.app, self.folder), 0)
            self.assertEqual(ctrl.return_value.show.call_count, 2)
        self.assertFalse((self.folder / "dictation.lock").exists())

    def test_second_instance_keeps_first_lock(self):
        lock = main.instance_lock(self.folder)
        self.assertIsNotNone(lock)
        try:
            with patch.object(main, "Controller") as ctrl, patch.object(main, "QMessageBox") as box:
                self.assertEqual(main.run(self.app, self.folder), 0)
                ctrl.assert_not_called()
                box.information.assert_called_once()
                self.assertIsNone(main.instance_lock(self.folder))
        finally:
            lock.unlock()

    def test_data_folder_error_is_distinct_from_duplicate(self):
        self.folder.touch()
        with patch.object(main, "QMessageBox") as box:
            self.assertEqual(main.run(self.app, self.folder), 1)
            box.critical.assert_called_once()
            box.information.assert_not_called()

    def test_startup_exception_releases_lock(self):
        with patch.object(main, "Controller", side_effect=RuntimeError("startup")):
            with self.assertRaisesRegex(RuntimeError, "startup"):
                main.run(self.app, self.folder)
        self.assertFalse((self.folder / "dictation.lock").exists())
