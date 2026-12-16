"""Read the shared KLX1 word-form index without unpacking a language into RAM."""
from pathlib import Path
import struct

import numpy as np


# Order on disk is defined by tools/swipe_pack.py, not by the physical keyboard.
_ALPHABET = {"ru": "абвгдежзийклмнопрстуфхцчшщъыьэюяё-", "en": "abcdefghijklmnopqrstuvwxyz'-"}
_SAMPLES = [6, 12, 19, 25]
_CELLS = np.arange(64, dtype=np.float32)
_LENGTHS = np.arange(256, dtype=np.float32) * .5


class FormIndex:
    """Directory indexed by endpoint letters, then packed gesture signatures."""

    def __init__(self, path: Path, language: str):
        self.alphabet = _ALPHABET[language]
        self.ru = language == "ru"
        self.limit = 480 if self.ru else 256
        self.width = 11 if self.ru else 9
        if path.stat().st_size < 16:
            raise ValueError("Truncated KLX1 index")
        raw = np.memmap(path, mode="r", dtype=np.uint8)
        magic, n, count, size = struct.unpack_from("<4sIII", raw)
        if magic != b"KLX1" or n != len(self.alphabet) or not 1 <= count <= 6_000_000:
            raise ValueError("Invalid KLX1 header")
        start = 16 + 4 * (n * n + 1)
        if len(raw) != start + 8 * count + size or not 5 * count <= size <= 27 * count:
            raise ValueError("Invalid KLX1 dimensions")
        # np.frombuffer views keep the read-only mapping alive. Only the small
        # directory is touched until a gesture chooses one or more buckets.
        self.edges = np.frombuffer(raw, "<u4", n * n + 1, 16)
        if self.edges[0] or self.edges[-1] != count or np.any(self.edges[1:] < self.edges[:-1]):
            raise ValueError("Invalid KLX1 directory")
        self.shapes = np.frombuffer(raw, "<u4", count, start)
        self.offsets = np.frombuffer(raw, "<u4", count, start + 4 * count)
        self.blob = memoryview(raw)[start + 8 * count:]
        self.grid = np.column_stack((_CELLS % 16 * self.width / 15, _CELLS // 16 * .8))

    def _word(self, idx):
        offset = int(self.offsets[idx])
        if offset + 5 > len(self.blob):
            raise ValueError("Invalid KLX1 offset")
        length, weight = struct.unpack_from("<BH", self.blob, offset)
        end = offset + 3 + length
        if not 2 <= length <= 24 or not weight or end > len(self.blob):
            raise ValueError("Invalid KLX1 entry")
        try:
            word = "".join(map(self.alphabet.__getitem__, self.blob[offset + 3:end]))
        except IndexError as error:
            raise ValueError("Invalid KLX1 spelling") from error
        return word, weight

    def candidates(self, trace, length, centers):
        """Shortlist matching paths using only endpoint buckets and four samples."""
        letters = self.alphabet.rstrip("'-")
        keys = np.asarray([centers[ch] for ch in letters], dtype=np.float32)
        board = keys[:-1] if self.ru else keys
        low = board.min(axis=0)
        span = board.max(axis=0) - low
        if np.any(span <= 0):
            return []
        scale = np.array([self.width, 2.4], np.float32) / span
        samples = (trace[_SAMPLES] - low) * scale
        lookup = ((self.grid[None, :, :] - samples[:, None, :]) ** 2).sum(axis=2)
        expected = length * (.78 * scale[0] + .22 * scale[1]) * 1.055
        length_cost = 1.7 * ((_LENGTHS - expected) / (.85 + .15 * expected)) ** 2

        distance = ((keys[:, None, :] - trace[[0, -1]]) ** 2).sum(axis=2)
        if self.ru:
            # Ё is on the number row; the directory stores it under Е.
            e = letters.index("е")
            distance[e] = np.minimum(distance[e], distance[-1])
            distance = distance[:-1]
        ends = distance[:, 0, None] + distance[None, :, 1]
        bound = min(2.65, ends.min() + 1.32)
        scores, rows = [], []
        for a, b in zip(*np.nonzero(ends <= bound)):
            bucket = a * len(self.alphabet) + b
            first, last = map(int, self.edges[bucket:bucket + 2])
            # No word strings or point arrays for the rejected paths. Bound
            # scratch storage even in the most populous endpoint buckets.
            for start in range(first, last, 32768):
                sig = self.shapes[start:min(last, start + 32768)]
                cost = length_cost[sig & 255] + 4.2 * ends[a, b]
                for k, shift in enumerate((8, 14, 20, 26)):
                    cost += lookup[k, (sig >> shift) & 63]
                take = (np.argpartition(cost, self.limit - 1)[:self.limit]
                        if len(cost) > self.limit else np.arange(len(cost)))
                rows.append(start + take)
                scores.append(cost[take])
        if not rows:
            return []
        ids = np.concatenate(rows)
        if len(ids) > self.limit:
            ids = ids[np.argpartition(np.concatenate(scores), self.limit - 1)[:self.limit]]
        return [self._word(index) for index in ids]
