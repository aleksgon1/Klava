"""Desktop entry point. The smoke test never opens the microphone."""
import sys
from pathlib import Path

from PySide6.QtCore import QLockFile, QSettings, QStandardPaths, QTimer
from PySide6.QtGui import QFont
from PySide6.QtWidgets import QApplication, QMessageBox

from lad import APP_NAME, __version__
from lad.art import application_icon
from lad.controller import Controller
from lad.ui import SHEET


def instance_lock(folder):
    """Return an acquired lock, or None only if another instance owns it."""
    folder.mkdir(parents=True, exist_ok=True)
    lock = QLockFile(str(folder / "dictation.lock"))
    lock.setStaleLockTime(0)
    # PySide6 requires a timeout. A second launch must never wait for the first.
    if lock.tryLock(0):
        return lock
    if lock.error() == QLockFile.LockError.LockFailedError:
        return None
    raise OSError(f"Не удалось создать файл блокировки в папке {folder} ({lock.error().name}).")


def smoke(app, folder):
    import numpy as np
    import sounddevice
    from lad.assets import STREAM
    from lad.engine import Engine
    from lad.targets import Backend, create_backend

    backend = create_backend()
    if sys.platform == "win32" and not backend.available:
        raise RuntimeError("Windows UI Automation unavailable")
    if instance_lock(folder) is not None:
        raise RuntimeError("A second application acquired the same lock")
    prefs = QSettings(str(folder / "smoke.ini"), QSettings.IniFormat)
    ctrl = Controller(Backend(), prefs, test=True)
    ctrl.show()
    ctrl.window.keys.setChecked(True)
    ctrl.window.mic.setChecked(True)
    ctrl.local_mic()
    app.processEvents()
    if not ctrl.keyboard.isVisible() or not ctrl.popup.isVisible():
        raise RuntimeError("Overlay not available")
    model = ctrl.models.speech() if ctrl.models else Engine(STREAM)
    model.accept(np.zeros(16000, dtype=np.float32))
    model.finish()
    model.reset()
    if ctrl.models and ctrl.model_path.is_file():
        from lad.polish import Polish
        if not ctrl.window.neural.isChecked():
            raise RuntimeError("Local Qwen or CPU runtime unavailable")
        ctrl.window.editor.insertPlainText("К")
        pipeline = Polish(ctrl.models.editor(ctrl.model_path), lambda _: None, timeout=30)
        try:
            pipeline.start()
            phrase = "Собственно говоря, я не могу в 15:30."
            pipeline.preview(phrase)
            if pipeline.finish(phrase) != "Я не могу в 15:30." or pipeline.failed:
                raise RuntimeError("Offline Qwen verification failed")
        finally:
            pipeline.close()
        ctrl.window.keys.setChecked(False)
    QTimer.singleShot(0, app.quit)
    return app.exec()


def run(app, folder, *, testing=False):
    try:
        lock = instance_lock(folder)
    except OSError as error:
        if testing:
            raise
        QMessageBox.critical(None, APP_NAME, f"Не удалось открыть папку приложения.\n{error}")
        return 1
    if lock is None:
        if testing:
            raise RuntimeError("Could not acquire the startup lock")
        QMessageBox.information(None, APP_NAME, "Клавдия уже запущена. Откройте окно из системного трея.")
        return 0
    try:
        if testing:
            return smoke(app, folder)
        ctrl = Controller()
        ctrl.show()
        return app.exec()
    finally:
        lock.unlock()


def main():
    app = QApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    app.setApplicationDisplayName(APP_NAME)
    app.setApplicationVersion(__version__)
    app.setWindowIcon(application_icon())
    if sys.platform == "win32":
        app.setFont(QFont("Segoe UI", 10))
    app.setStyleSheet(SHEET)
    app.setQuitOnLastWindowClosed(False)
    if "--smoke-test" in sys.argv:
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as directory:
            return run(app, Path(directory), testing=True)
    folder = Path(QStandardPaths.writableLocation(QStandardPaths.AppLocalDataLocation))
    return run(app, folder)


if __name__ == "__main__":
    sys.exit(main())
