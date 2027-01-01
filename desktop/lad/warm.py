"""Keep model weights warm while the window is visible. Never keep session text."""
from pathlib import Path
from threading import Event, Lock, Thread

from .assets import STREAM
from .engine import Engine
from .qwen import Qwen


class _Speech:
    def __init__(self, serial):
        self.ready, self.release = Event(), Event()
        self.engine = None
        Thread(target=self._load, args=(serial,), name="Klavdia GigaAM", daemon=True).start()

    def _load(self, serial):
        with serial:
            # Retry once before releasing either consumer. Qwen must not race the retry.
            for _ in range(2):
                if self.release.is_set():
                    return
                try:
                    self.engine = Engine(STREAM)
                    break
                except Exception:
                    continue
            self.ready.set()
            if self.engine is not None:
                # Destroy the ONNX sessions on this worker, never on the UI thread.
                self.release.wait()
                self.engine = None


class _Editor:
    """The loader owns Qwen and closes it after any in-flight inference unwinds."""

    def __init__(self, path, serial, speech):
        self.path = path
        self.model = None
        self.ready, self.stopped = Event(), Event()
        self.inference = Lock()
        Thread(target=self._load, args=(serial, speech), name="Klavdia Qwen loader",
               daemon=True).start()

    def _load(self, serial, speech):
        with serial:
            self._run(speech)

    def _run(self, speech):
        try:
            if speech is not None:
                while not speech.ready.wait(0.05):
                    if self.stopped.is_set():
                        return
                if speech.engine is None or speech.release.is_set():
                    return
            if self.stopped.is_set():
                return
            self.model = Qwen(self.path)
            if not self.stopped.is_set() and self.model.warmup():
                self.ready.set()
                self.stopped.wait()
        except Exception:
            pass  # Signal unavailability without retaining the exception or its frames.
        finally:
            self.stopped.set()
            self.ready.set()
            if self.model is not None:
                with self.inference:
                    self.model.close()

    def stop(self):
        if self.stopped.is_set():
            return
        self.stopped.set()
        self.ready.set()
        if self.model is not None:
            self.model.cancel()  # Interrupt warmup/inference without waiting for either.


class _SessionEditor:
    """A recording borrows the editor. Only cancellation destroys the shared process."""

    def __init__(self, editor):
        self._editor = editor
        self._closed = Event()

    def warmup(self):
        self._editor.ready.wait()
        return not self._closed.is_set() and not self._editor.stopped.is_set()

    def generate(self, prompt, max_tokens):
        editor = self._editor
        if not self.warmup():
            return ""
        with editor.inference:
            if self._closed.is_set() or editor.stopped.is_set():
                return ""
            answer = editor.model.generate(prompt, max_tokens)
            return "" if self._closed.is_set() or editor.stopped.is_set() else answer

    def cancel(self):
        if not self._closed.is_set():
            self._closed.set()
            self._editor.stop()

    def close(self):
        self._closed.set()


class WarmModels:
    def __init__(self):
        self._lock = Lock()
        # Native model creation may be uninterruptible. Serialize generations on
        # the loaders, so hide/show never overlaps allocations or waits in the UI.
        self._speech_serial, self._editor_serial = Lock(), Lock()
        self._speech = self._editor = None

    def prepare_speech(self):
        with self._lock:
            if self._speech is None:
                self._speech = _Speech(self._speech_serial)
            return self._speech

    def speech(self) -> Engine:
        """Called by the single audio consumer. Each recording also resets on exit."""
        load = self.prepare_speech()
        load.ready.wait()
        with self._lock:
            if self._speech is not load:
                raise RuntimeError("Speech model released")
            engine = load.engine
            if engine is None:
                self._speech = None
                raise RuntimeError("Speech model unavailable")
        engine.reset()
        return engine

    def prepare_editor(self, path: Path):
        if self._editor is None or self._editor.path != path or self._editor.stopped.is_set():
            self.release_editor()
            with self._lock:
                speech = self._speech
            self._editor = _Editor(path, self._editor_serial, speech)

    def editor(self, path: Path):
        self.prepare_editor(path)
        return _SessionEditor(self._editor)

    def release_editor(self):
        if self._editor is not None:
            self._editor.stop()
            self._editor = None

    def clear(self):
        self.release_editor()
        with self._lock:
            if self._speech is not None:
                self._speech.release.set()
                self._speech.ready.set()
                self._speech = None
