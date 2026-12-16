"""Streaming GigaAM v4 RNN-T (640 ms), with the same frontend as Клавдия for Android.

Use one Engine on one worker. Feed only new samples and replace the displayed
hypothesis on each update. Recording, downloads and text insertion live elsewhere.
"""

from pathlib import Path

import numpy as np
from numpy.lib.stride_tricks import sliding_window_view


_BLANK = 1024
_WINDOW = 320
_HOP = 160
_FRAMES = 64
_OVERLAP = _WINDOW - _HOP
_PACKET = _FRAMES * _HOP + _OVERLAP
_HANN = np.hanning(_WINDOW + 1)[:-1]  # Periodic, without centering or padding.


def _mel_filters() -> np.ndarray:
    # HTK triangular filters at 50 Hz per FFT bin, without area normalization.
    edges = 700 * ((1 + 8000 / 700) ** (np.arange(66) / 65) - 1) / 50
    left, peak, right = sliding_window_view(edges, 3).T[:, :, None]
    bins = np.arange(_WINDOW // 2 + 1)
    slopes = np.minimum((bins - left) / (peak - left), (right - bins) / (right - peak))
    return np.maximum(0, slopes)


_MEL = _mel_filters()


def _features(samples: np.ndarray) -> tuple[np.ndarray, int]:
    """Convert 1–64 complete windows to [1, mel band, time] and a valid length."""
    frames = sliding_window_view(samples, _WINDOW)[::_HOP]
    power = np.abs(np.fft.rfft(frames * _HANN)) ** 2
    # At this size an einsum avoids waking a BLAS thread pool every packet.
    mel = np.einsum("bf,tf->bt", _MEL, power)
    features = np.zeros((1, 64, _FRAMES), dtype=np.float32)
    features[0, :, :len(frames)] = np.log(np.clip(mel, 1e-9, 1e9))
    return features, len(frames)


def _tokens(path: Path) -> list[str]:
    result = []
    for line in path.read_text(encoding="utf-8").splitlines():
        piece, _, index = line.rpartition(" ")
        if index != str(len(result)):
            raise ValueError("Нарушен порядок токенов GigaAM")
        result.append(piece.replace("▁", " "))
    if len(result) != _BLANK + 1 or result[_BLANK] != "<blk>":
        raise ValueError("Неверная таблица токенов GigaAM")
    return result


def _open(folder: Path, part: str, threads: int = 1):
    import onnxruntime as ort

    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    options.add_session_config_entry("session.intra_op.allow_spinning", "0")
    options.add_session_config_entry("mlas.disable_kleidiai", "1")
    return ort.InferenceSession(
        str(folder / f"v4_rnnt_640ms_{part}.onnx"),
        sess_options=options,
        providers=["CPUExecutionProvider"],
    )


class _Recurrent:
    """Carry only the previous packet's cache, using the exported graph names."""

    def __init__(self, session):
        self.session = session
        self.outputs = [info.name for info in session.get_outputs()]
        self.initial = {}
        self.feedback = {}
        for info in session.get_inputs():
            name = info.name
            if name in {"features", "feature_lengths", "x"}:
                continue
            shape = tuple(1 if dim == "batch_size" else dim for dim in info.shape)
            dtype = {"tensor(int64)": np.int64, "tensor(float)": np.float32}[info.type]
            self.initial[name] = np.zeros(shape, dtype=dtype)
            self.feedback[name] = {"hi": "ho", "ci": "co"}.get(name, "next_" + name)
        self.reset()

    def reset(self):
        self.state = self.initial

    def run(self, **data) -> dict[str, np.ndarray]:
        result = self.session.run(None, {**self.state, **data})
        out = dict(zip(self.outputs, result, strict=True))
        self.state = {name: out[key] for name, key in self.feedback.items()}
        return out


class Engine:
    """Offline recognizer. Reuse loaded model weights across utterances."""

    def __init__(self, model_dir: Path):
        folder = Path(model_dir)
        self._tokens = _tokens(folder / "tokens.e2e.txt")
        self._front = _Recurrent(_open(folder, "stream_frontend"))
        self._encoder = _Recurrent(_open(folder, "stream_step.int8", threads=3))
        self._decoder = _Recurrent(_open(folder, "e2e_decoder"))
        self._joint = _open(folder, "e2e_joint")
        self._pcm = np.empty(_PACKET, dtype=np.float32)
        self.reset()

    def _clear_stream(self):
        self._pcm.fill(0)
        self._size = 0
        self._front.reset()
        self._encoder.reset()
        self._decoder.reset()
        self._prediction = None

    def reset(self) -> None:
        """Start a new utterance, discarding any unfinished one."""
        self._clear_stream()
        self._text = ""
        self._finished = False

    def accept(self, samples: np.ndarray) -> str:
        """Consume new 16 kHz mono float samples in [-1, 1], return the full text."""
        if self._finished:
            raise RuntimeError("Вызовите reset() перед следующей диктовкой")
        samples = np.asarray(samples, dtype=np.float32)
        if samples.ndim != 1:
            raise ValueError("Ожидался одномерный массив моносигнала")
        while len(samples):
            n = min(_PACKET - self._size, len(samples))
            self._pcm[self._size:self._size + n] = samples[:n]
            self._size += n
            samples = samples[n:]
            if self._size == _PACKET:
                self._process()
                self._pcm[:_OVERLAP] = self._pcm[-_OVERLAP:]
                self._size = _OVERLAP
        return self._text.rstrip()

    def finish(self) -> str:
        """Process the tail once. Only full spectral windows contribute."""
        if not self._finished:
            if self._size >= _WINDOW:
                self._process()
            self._clear_stream()
            self._finished = True
        return self._text.rstrip()

    def _predict(self, token: int):
        result = self._decoder.run(x=np.array([[token]], dtype=np.int64))
        self._prediction = result["dec"].transpose(0, 2, 1)

    def _process(self):
        features, frames = _features(self._pcm[:self._size])
        front = self._front.run(features=features, feature_lengths=np.array([frames], np.int64))
        result = self._encoder.run(
            features=front["pre_encoded"], feature_lengths=front["encoded_lengths"]
        )
        count = int(result["encoded_lengths"][0])
        if count and self._prediction is None:
            self._predict(_BLANK)
        pieces = []
        for index in range(count):
            frame = np.ascontiguousarray(result["encoded"][:, :, index:index + 1])
            for _ in range(10):  # Bound emissions per encoder frame, as on Android.
                inputs = {"enc": frame, "dec": self._prediction}
                logits = self._joint.run(["joint"], inputs)[0].ravel()
                token = int(logits.argmax())
                if logits[token] <= logits[_BLANK]:
                    break
                if token:  # Skip <unk> in text, but still advance the predictor.
                    pieces.append(self._tokens[token])
                self._predict(token)
        if pieces:
            self._text = (self._text + "".join(pieces)).lstrip()
