"""Desktop entry point. The smoke test never opens the microphone."""
import sys
from pathlib import Path

from PySide6.QtCore import QLockFile, QSettings, QStandardPaths
from PySide6.QtGui import QFont, QIcon
from PySide6.QtWidgets import QApplication, QMessageBox

from lad import APP_NAME, __version__
from lad.art import LOGO, render
from lad.controller import Controller
from lad.ui import SHEET


def smoke(app):
    import tempfile
    import numpy as np
    import sounddevice
    from lad.assets import STREAM
    from lad.engine import Engine
    from lad.targets import Backend, create_backend

    backend = create_backend()
    if sys.platform == "win32" and not backend.available:
        raise RuntimeError("Windows UI Automation unavailable")
    with tempfile.TemporaryDirectory() as directory:
        prefs = QSettings(str(Path(directory) / "smoke.ini"), QSettings.IniFormat)
        ctrl = Controller(Backend(), prefs, test=True)
        ctrl.show()
        ctrl.window.keys.setChecked(True)
        ctrl.window.mic.setChecked(True)
        ctrl.local_mic()
        app.processEvents()
        if not ctrl.keyboard.isVisible() or not ctrl.popup.isVisible():
            raise RuntimeError("Overlay not available")
        model = Engine(STREAM)
        model.accept(np.zeros(16000, dtype=np.float32))
        model.finish()
        ctrl.shutdown()
    return 0


def main():
    app = QApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    app.setApplicationDisplayName(APP_NAME)
    app.setApplicationVersion(__version__)
    app.setWindowIcon(QIcon(render(LOGO, 128)))
    if sys.platform == "win32":
        app.setFont(QFont("Segoe UI", 10))
    app.setStyleSheet(SHEET)
    app.setQuitOnLastWindowClosed(False)
    if "--smoke-test" in sys.argv:
        return smoke(app)
    folder = Path(QStandardPaths.writableLocation(QStandardPaths.AppLocalDataLocation))
    folder.mkdir(parents=True, exist_ok=True)
    lock = QLockFile(str(folder / "dictation.lock"))
    lock.setStaleLockTime(0)
    if not lock.tryLock():
        QMessageBox.information(None, APP_NAME, "Клавдия уже запущена. Откройте окно из системного трея.")
        return 0
    ctrl = Controller()
    ctrl.show()
    return app.exec()


if __name__ == "__main__":
    sys.exit(main())
