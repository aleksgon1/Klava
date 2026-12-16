"""Local gesture decoder shared by the desktop RU and EN layouts.

Keep the feature order in sync with tools/swipe_train.py and PredictTrace.kt.
All coordinates are expressed in units of one key width.
"""

from pathlib import Path
import struct

import numpy as np


_N, _BAND, _LIMIT = 32, 5, 48
_T = np.linspace(0, 1, _N, dtype=np.float32)
_SPARSE = np.arange(3, 28, 3)
_ALPHABETS = {"ru": "абвгдеёжзийклмнопрстуфхцчшщъыьэюя",
              "en": "abcdefghijklmnopqrstuvwxyz'"}


def _sq(v):
    return (v * v).sum(axis=-1)


def _norm(v):
    return np.sqrt(_sq(v))


def _sample(xy, distance, times):
    """Interpolate a batch of paths at a fraction of each path's arc length."""
    t = distance[:, -1:] * times
    left = (distance[:, None, 1:-1] < t[:, :, None]).sum(axis=2)
    row = np.arange(len(xy))[:, None]
    start = distance[row, left]
    width = distance[row, left + 1] - start
    ratio = ((t - start) / width.clip(min=1e-6)).clip(0, 1)
    a = xy[row, left]
    return a + ratio[:, :, None] * (xy[row, left + 1] - a)


def _features(trace, length, paths, lengths, counts):
    delta = trace - paths
    d = _norm(delta)
    offset = delta.mean(1)
    error = length - lengths
    ratio = error / (lengths + 1)
    cols = [d[:, 0], d[:, -1], d[:, 0]**2 + d[:, -1]**2,
            abs(delta[:, 0, 0]) + abs(delta[:, -1, 0]),
            abs(delta[:, 0, 1]) + abs(delta[:, -1, 1]),
            ratio, abs(ratio), abs(error), np.full_like(lengths, length), lengths,
            counts, d.mean(1), d.max(1), _norm(offset), _norm(delta - offset[:, None]).mean(1)]

    # Dynamic time warping in a five-sample band. Each cell handles all words.
    cost = _sq(trace[:, None, None] - paths.transpose(1, 0, 2))
    row = np.arange(_N)
    cost[abs(row[:, None] - row) > _BAND] = np.inf
    dp = np.full((_N + 1, _N + 1, len(paths)), np.inf, dtype=np.float32)
    dp[0, 0] = 0
    for i in range(_N):
        for j in range(max(0, i - _BAND), min(_N, i + _BAND + 1)):
            step = np.minimum(dp[i, j + 1], dp[i + 1, j]) + .035
            dp[i + 1, j + 1] = cost[i, j] + np.minimum(dp[i, j], step)
    dtw = np.sqrt(dp[-1, -1] / _N)
    a, b = cost.min(axis=1), cost.min(axis=0)
    cols.extend((dtw, np.sqrt(a.mean(0)), np.sqrt(b.mean(0)),
                 np.sqrt(a.max(0)), np.sqrt(b.max(0))))
    u, v = trace[2:] - trace[:-2], paths[:, 2:] - paths[:, :-2]
    angle = 1 - (u * v).sum(-1) / np.maximum(_norm(u) * _norm(v), 1e-6)
    cols.extend((angle[:, 0], angle[:, -1], angle.mean(1), dtw / (length + 3)))
    return np.stack(cols, axis=1).astype(np.float32)


class SwipeNet:
    """32-unit ReLU ranker. Frequencies never enter the neural network."""

    def __init__(self, file: Path):
        raw = file.read_bytes()
        if len(raw) != 3532 or raw[:12] != struct.pack(">4sii", b"SWN1", 24, 32):
            raise ValueError("Invalid SWN1 model")
        params = np.frombuffer(raw, dtype=">f4", offset=12).astype(np.float32)
        self.mean, self.scale, weights, self.bias, self.output = np.split(params, [24, 48, 816, 848])
        if not np.isfinite(params).all() or np.any(self.scale <= 0):
            raise ValueError("Invalid SwipeNet parameters")
        self.weights = weights.reshape(32, 24)

    def score(self, features):
        x = ((features - self.mean) * self.scale).clip(-6, 6)
        return np.maximum(0, x @ self.weights.T + self.bias) @ self.output


class Swipe:
    """Index one language. No recording of previous words or user gestures."""

    def __init__(self, directory: Path, language: str):
        self.net = SwipeNet(directory / "swipe.bin")
        self.alphabet = _ALPHABETS[language]
        allowed = set(self.alphabet)
        vocab = {}
        for suffix in (".tsv", ".extra.tsv"):
            path = directory / (language + suffix)
            if suffix == ".extra.tsv" and not path.exists():
                continue
            with path.open(encoding="utf-8") as stream:
                for line in stream:
                    word, freq = line.split("\t")
                    if 2 <= len(word) <= 24 and set(word) <= allowed:
                        vocab.setdefault(word, int(freq))
        if not vocab:
            raise ValueError("Empty swipe dictionary")
        self.words = list(vocab)
        self.prior = .24 * np.log1p(np.asarray(list(vocab.values()), np.float32))
        # Use one byte per letter. Repeating the final key adds no arc length.
        width = max(map(len, self.words))
        padded = [word.ljust(width, word[-1]) for word in self.words]
        ids = np.zeros(max(map(ord, self.alphabet)) + 1, np.uint8)
        for i, ch in enumerate(self.alphabet):
            ids[ord(ch)] = i
        self.codes = ids[np.asarray(padded, dtype=f"U{width}").view(np.uint32).reshape(-1, width)]
        if language == "ru":
            # Accept either е or ё when tracing a word spelled with ё.
            special = self.alphabet.index("ё")
            alias = np.flatnonzero((self.codes == special).any(1))
            alternate = self.codes[alias]
            alternate[alternate == special] = self.alphabet.index("е")
            self.codes = np.concatenate([self.codes, alternate])
            self.prior = np.concatenate([self.prior, self.prior[alias]])
            self.words.extend(self.words[i] for i in alias)

    def decode(self, points: list[tuple[float, float]],
               centers: dict[str, tuple[float, float]]) -> list[str]:
        """Rank up to three distinct words for a complete gesture."""
        if not 2 <= len(points) <= 8192:
            return []
        gesture = np.asarray(points, dtype=np.float32)
        if gesture.shape != (len(points), 2) or not np.isfinite(gesture).all():
            return []
        cumulative = np.zeros(len(points), np.float32)
        cumulative[1:] = _norm(np.diff(gesture, axis=0)).cumsum()
        length = cumulative[-1]
        if not np.isfinite(length) or length < .4:
            return []
        trace = _sample(gesture[None], cumulative[None], _T)[0]
        keys = np.asarray([centers[k] for k in self.alphabet], np.float32)

        # Lookup endpoints by letter before materialising any full paths.
        start = _sq(keys - trace[0])[self.codes[:, 0]]
        end = _sq(keys - trace[-1])[self.codes[:, -1]]
        endpoints = start + end
        ids = np.flatnonzero((start < 2.56) & (end < 2.56) & (endpoints <= 4))
        xy = keys[self.codes[ids]]
        dist = np.zeros(xy.shape[:2], np.float32)
        dist[:, 1:] = _norm(np.diff(xy, axis=1)).cumsum(axis=1)
        total = dist[:, -1]
        valid = (total >= .25) & (total <= 3.8 + 1.9 * length) & (length <= 3.8 + 1.65 * total)
        ids, xy, dist = ids[valid], xy[valid], dist[valid]
        if not len(ids):
            return []
        rough = _sample(xy, dist, _T[_SPARSE]) - trace[_SPARSE]
        penalty = 2.56 * endpoints[ids] + _sq(rough).sum(1)
        best = np.argpartition(penalty, min(_LIMIT, len(ids)) - 1)[:_LIMIT]
        ids, xy, dist = ids[best], xy[best], dist[best]
        counts = 1 + (np.diff(dist, axis=1) > .001).sum(1)
        paths = _sample(xy, dist, _T)
        features = _features(trace, length, paths, dist[:, -1], counts)
        scores = self.net.score(features) + self.prior[ids]
        result = []
        for i in np.argsort(-scores):
            word = self.words[ids[i]]
            if features[i, 15] <= 1.55 and word not in result:
                result.append(word)
                if len(result) == 3:
                    break
        return result
