"""One local editor for one recording. Never pass editor context to the model."""
from threading import Condition, Thread
from time import monotonic

from .concise import revise, spans
from .fillers import clean_dictation
from .repairs import Repair, render


class Polish:
    """Keep only the latest ASR hypothesis. Match replies to exact sentences."""

    def __init__(self, editor, status, timeout=12.0, *, repairs=False):
        self.editor, self.status, self.timeout = editor, status, timeout
        self.cv = Condition()
        self.closed = self.failed = self.final = False
        self.answers = {}
        self.repairs = repairs
        self.review = None
        self.parts = []
        self.source = ""
        self.thread = None

    def start(self):
        if self.thread is None and not self.closed:
            self.thread = Thread(target=self._run, name="Klavdia Qwen", daemon=True)
            self.thread.start()

    def _pending(self):
        return next((s for _, _, s in self.parts if s not in self.answers), None)

    def _run(self):
        try:
            if self.closed:
                return
            self.status("Загружаю Qwen…")
            if not self.editor.warmup():
                raise RuntimeError("Model unavailable")
            if not self.closed:
                self.status("Qwen готов")
            while True:
                with self.cv:
                    self.cv.wait_for(lambda: self.closed or self._pending() is not None)
                    if self.closed:
                        break
                    sentence = self._pending()
                approved = []
                reply = revise(sentence, self._generate, approved if self.repairs else None)
                with self.cv:
                    if not self.closed and any(s == sentence for _, _, s in self.parts):
                        self.answers[sentence] = (reply or sentence, approved)
                    self.cv.notify_all()
        except Exception:
            with self.cv:
                if not self.closed:
                    self.failed = True
                    self.status("Qwen недоступен · обычная очистка")
                self.cv.notify_all()
        finally:
            self.editor.close()

    def _generate(self, prompt, limit):
        answer = self.editor.generate(prompt, limit)
        if not answer and not self.closed:
            self.status("Qwen не ответил · обычная очистка")
        return answer

    def _set(self, raw, final):
        if self.closed:
            return
        if raw != self.source or final != self.final:
            self.source, self.final = raw, final
            self.parts = [(a, b, raw[a:b]) for a, b in spans(raw, final, self.repairs)]
            active = {s for _, _, s in self.parts}
            self.answers = {s: v for s, v in self.answers.items() if s in active}
            self.cv.notify_all()

    def _view(self, fallback=False):
        result = []
        start = offset = 0
        changes = []
        for a, b, sentence in self.parts:
            result.append(self.source[start:a])
            offset += a - start
            answer, edits = self.answers.get(sentence, (None, ()))
            if not answer and fallback:
                answer = clean_dictation(sentence)
            changes.extend(Repair(c.start + offset, c.end + offset, c.before, c.after) for c in edits)
            answer = answer or sentence
            result.append(answer)
            offset += len(answer)
            start = b
        result.append(self.source[start:])
        source = "".join(result)
        if changes and self.final:
            self.review = (source, changes)
        return render(source, changes, set()) if changes else source

    def preview(self, raw):
        with self.cv:
            self._set(raw, False)
            return self._view()

    def finish(self, raw):
        # The microphone is already closed. Only the audio worker waits here.
        with self.cv:
            if self.closed:
                return raw
            self._set(raw, True)
            deadline = monotonic() + self.timeout
            while not self.failed and not self.closed and self._pending() is not None:
                left = deadline - monotonic()
                if left <= 0:
                    self.failed = True
                    self.status("Qwen не успел · обычная очистка остатка")
                    break
                self.cv.wait(left)
            return self._view(fallback=True) or raw

    def close(self, interrupt=False):
        with self.cv:
            if self.closed:
                return
            self.closed = True
            self.parts.clear()
            self.answers.clear()
            self.source = ""
            self.cv.notify_all()
        if interrupt or self.failed:
            self.editor.cancel()

    def cancel(self):
        self.review = None
        self.close(interrupt=True)
