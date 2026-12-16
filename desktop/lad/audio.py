"""Single-consumer audio pipeline. No disk queue or transcript history."""
from queue import Empty, Full, Queue
from threading import Event
from time import monotonic

import numpy as np
import soxr
from PySide6.QtCore import QThread, Signal

from .assets import STREAM


class AudioError(RuntimeError):
    pass


class Session(QThread):
    opened = Signal()
    level = Signal(float)
    partial = Signal(str)

    def __init__(self, engine=None, audio=None):
        super().__init__()
        self.engine = engine
        self.audio = audio
        self.text = self.error = ""
        self.stopping = Event()
        self.cancelled = False
        self.blocks = Queue(maxsize=200)  # at most 16 seconds, including model load
        self.overflow = Event()

    def stop(self, cancel=False):
        self.cancelled |= cancel
        self.stopping.set()

    def _callback(self, data, frames, timing, status):
        if not self.stopping.is_set():
            if status and status.input_overflow:
                self.overflow.set()
            try:
                self.blocks.put_nowait(data[:, 0].copy())
            except Full:
                self.overflow.set()

    def run(self):
        try:
            if self.audio is None:
                import sounddevice
                self.audio = sounddevice
            self._record()
        except AudioError as err:
            self.error = str(err)
        except Exception as err:
            if isinstance(err, getattr(self.audio, "PortAudioError", ())):
                self.error = "Проверьте микрофон и разрешение на его использование."
            else:
                self.error = "Сбой распознавания. Проверьте установку Клавдии и файлы модели."
                self.engine = None
        finally:
            if self.engine is not None:
                self.engine.reset()
            if self.cancelled:
                self.text = ""
            self.blocks = None

    def _record(self):
        rate = round(self.audio.query_devices(kind="input")["default_samplerate"])
        convert = soxr.ResampleStream(rate, 16000, 1, quality="HQ") if rate != 16000 else None
        if self.stopping.is_set():
            return
        with self.audio.InputStream(samplerate=rate, channels=1, dtype="float32",
                                    blocksize=round(rate * 0.08), callback=self._callback) as stream:
            self.opened.emit()
            if self.engine is None:
                from .engine import Engine
                self.engine = Engine(STREAM)
            last_audio = monotonic()
            while not self.stopping.is_set():
                if self.overflow.is_set():
                    raise AudioError("Пропуск звука. Сохранили распознанную часть в окне Клавдии.")
                try:
                    samples = self.blocks.get(timeout=0.15)
                except Empty:
                    if not stream.active or monotonic() - last_audio > 5:
                        raise AudioError("Микрофон отключился. Проверьте подключение.")
                    continue
                last_audio = monotonic()
                self.level.emit(min(1.0, float(np.sqrt(np.mean(samples ** 2))) * 10))
                self._accept(samples, convert)

        if self.cancelled:
            return
        while not self.blocks.empty() and not self.cancelled:
            self._accept(self.blocks.get_nowait(), convert)
        if self.cancelled:
            return
        if convert:
            self.engine.accept(convert.resample_chunk(np.empty(0, np.float32), last=True))
        self.text = self.engine.finish()
        if self.overflow.is_set():
            raise AudioError("Пропуск звука. Проверьте результат в окне Клавдии.")

    def _accept(self, samples, convert):
        feed = convert.resample_chunk(samples) if convert else samples
        text = self.engine.accept(feed)
        if text != self.text:
            self.text = text
            self.partial.emit(text)
