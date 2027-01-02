"""Local gesture decoder shared by the desktop RU and EN layouts.

Keep the feature order in sync with tools/swipe_train.py and PredictTrace.kt.
All coordinates are expressed in units of one key width.
"""

from pathlib import Path
import struct

import numpy as np

from .forms import FormIndex
from .gesture import Choice
from .language import Language


_N, _BAND, _LIMIT = 32, 5, 48
_T = np.linspace(0, 1, _N, dtype=np.float32)
_SPARSE = np.arange(3, 28, 3)
# Only cells inside this band contribute to the five alignment features.
_I, _J = np.nonzero(np.abs(np.subtract.outer(np.arange(_N), np.arange(_N))) <= _BAND)
_DEPTH, _OFFSET = _I + _J + 2, _I - _J + _BAND + 1
_ALPHABETS = {"ru": "абвгдеёжзийклмнопрстуфхцчшщъыьэюя",
              "en": "abcdefghijklmnopqrstuvwxyz'"}


def _sq(v):
    # All coordinates are 2-D. Avoid a separate reduction per point.
    x, y = v[..., 0], v[..., 1]
    return x * x + y * y


def _norm(v):
    return np.sqrt(_sq(v))


def _sample(xy, distance, times):
    """Interpolate a batch of paths at a fraction of each path's arc length."""
    t = distance[:, -1:] * times
    left = (distance[:, None, 1:-1] < t[:, :, None]).sum(axis=2, dtype=np.int32)
    left += (np.arange(len(xy)) * distance.shape[1])[:, None]
    start = distance.take(left)
    width = distance.take(left + 1) - start
    ratio = ((t - start) / width.clip(min=1e-6)).clip(0, 1)
    points = xy.reshape(-1, 2)
    a = points.take(left, axis=0)
    return a + ratio[:, :, None] * (points.take(left + 1, axis=0) - a)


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

    # Cells with equal i+j are independent. Store the band by (i+j, i-j)
    # and advance a whole anti-diagonal at a time, including all words.
    # Keep j contiguous so the following float32 means use the same reduction order.
    cost = np.full((_N, len(paths), _N), np.inf, np.float32).transpose(0, 2, 1)
    band = _sq(trace[_I, None] - paths[:, _J].transpose(1, 0, 2))
    cost[_I, _J] = band
    dp = np.full((2 * _N + 1, 2 * _BAND + 3, len(paths)), np.inf, np.float32)
    dp[0, _BAND + 1] = 0
    dp[_DEPTH, _OFFSET] = band
    for k in range(2, len(dp)):
        step = np.minimum(dp[k - 1, :-2], dp[k - 1, 2:]) + .035
        dp[k, 1:-1] += np.minimum(dp[k - 2, 1:-1], step)
    dtw = np.sqrt(dp[-1, _BAND + 1] / _N)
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
    """Index one language. Context and personal spelling are per-gesture inputs."""

    def __init__(self, directory: Path, language: str):
        self.net = SwipeNet(directory / "swipe.bin")
        self.alphabet = _ALPHABETS[language]
        try:
            self.model = Language(directory / (language + ".bin"))
        except (OSError, ValueError):
            # Older dictionaries include only geometry and word frequencies.
            self.model = None
        index = directory / (language + ".klx")
        self.forms = FormIndex(index, language) if index.is_file() else None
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
        self._ids = np.zeros(max(map(ord, self.alphabet)) + 1, np.uint8)
        for i, ch in enumerate(self.alphabet):
            self._ids[ord(ch)] = i
        self.words, self.prior, self.codes = self._paths(list(vocab), list(vocab.values()))
        self.edges = self.codes[:, 0].astype(np.uint16) * len(self.alphabet) + self.codes[:, -1]

    def _paths(self, words, weights, *, folded=False):
        prior = .24 * np.log1p(np.asarray(weights, np.float32))
        # Long-tail punctuation has no separate gesture. Preserve the original
        # spelling for display, including apostrophes, hyphens and Ё.
        paths = [w.replace("-", "").replace("'", "") for w in words] if folded else words
        if any(len(path) < 2 for path in paths):
            raise ValueError("Invalid gesture spelling")
        # Repeating the final key adds no arc length.
        padded = [path.ljust(24, path[-1]) for path in paths]
        codes = self._ids[np.asarray(padded, dtype="U24").view(np.uint32).reshape(-1, 24)]
        if "ё" in self.alphabet:
            # Accept either е or ё when tracing a word spelled with ё.
            special = self.alphabet.index("ё")
            alias = np.flatnonzero((codes == special).any(1))
            alternate = codes[alias]
            alternate[alternate == special] = self.alphabet.index("е")
            codes = np.concatenate([codes, alternate])
            prior = np.concatenate([prior, prior[alias]])
            words.extend(words[i] for i in alias)
        return words, prior, codes

    def decode(self, points: list[tuple[float, float]],
               centers: dict[str, tuple[float, float]], *, context="", personal=None) -> list[str]:
        """Rank up to three distinct words for a complete gesture."""
        return [c.word for c in self.ranked(points, centers, context=context, personal=personal, limit=3)]

    def ranked(self, points, centers, *, context="", personal=None, limit=10) -> list[Choice]:
        """Expose the path score for phrase decoding. Run the geometry network just once."""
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
        start = _sq(keys - trace[0])
        end = _sq(keys - trace[-1])
        a, b = start[:, None], end[None, :]
        eligible = (a < 2.56) & (b < 2.56) & (a + b <= 4)
        base = np.flatnonzero(eligible.take(self.edges))
        codes, prior = self.codes[base], self.prior[base]
        personal = personal or {}
        alphabet = set(self.alphabet + "-'")
        local = [w for w in personal if 2 <= len(w) <= 24
                 and set(w) <= alphabet
                 and len(w.replace("-", "").replace("'", "")) >= 2]
        added = []
        extra = self.forms.candidates(trace, length, centers) if self.forms is not None else []
        # Keep personal entries outside the shared model. Fold punctuation for geometry only.
        extra.extend((w, 1000) for w in local)
        if extra:
            words, weights = zip(*extra)
            added, bonus, paths = self._paths(list(words), weights, folded=True)
            codes = np.concatenate([codes, paths])
            prior = np.concatenate([prior, bonus])

        endpoints = start[codes[:, 0]] + end[codes[:, -1]]
        # Compute each physical key-to-key distance once per gesture.
        links = _norm(keys[:, None] - keys[None, :])
        dist = np.zeros(codes.shape, np.float32)
        np.cumsum(links[codes[:, :-1], codes[:, 1:]], axis=1, out=dist[:, 1:])
        total = dist[:, -1]
        valid = ((total >= .25) & (total <= 3.8 + 1.9 * length) &
                 (length <= 3.8 + 1.65 * total) & (endpoints <= 4))
        ids = np.flatnonzero(valid)
        if not len(ids):
            return []
        xy, dist = keys.take(codes[ids], axis=0), dist[ids]
        rough = _sample(xy, dist, _T[_SPARSE]) - trace[_SPARSE]
        penalty = 2.56 * endpoints[ids] + _sq(rough).sum(1)
        # Reserve the original short list for common words. A dense bucket
        # of rare inflections must not evict them before SwipeNet can rank.
        def shortlist(cost):
            if len(cost) <= _LIMIT:
                return np.arange(len(cost))
            return np.argpartition(cost, _LIMIT - 1)[:_LIMIT]

        split = np.searchsorted(ids, len(base))
        best = np.concatenate([shortlist(penalty[:split]), split + shortlist(penalty[split:])])
        ids, xy, dist = ids[best], xy[best], dist[best]
        counts = 1 + (np.diff(dist, axis=1) > .001).sum(1)
        paths = _sample(xy, dist, _T)
        features = _features(trace, length, paths, dist[:, -1], counts)
        scores = self.net.score(features) + prior[ids]
        words = [self.words[base[i]] if i < len(base) else added[i-len(base)] for i in ids]
        suggest = self.model.relevance(context) if self.model and context else None
        for i, word in enumerate(words):
            # Context can resolve close alternatives, never admit a distant swipe.
            if suggest:
                scores[i] += .52 * suggest(word)
            if word in personal:
                scores[i] += personal[word][1]
        result, seen = [], set()
        for i in np.argsort(-scores):
            word = words[i]
            if word in personal:
                word = personal[word][0]
            if features[i, 15] <= 1.55 and word not in seen:
                seen.add(word)
                result.append(Choice(word, float(scores[i]), float(features[i, 15])))
                if len(result) == limit:
                    break
        return result
