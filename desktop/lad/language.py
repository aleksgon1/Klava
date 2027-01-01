"""CPU inference for the same LAD1 + CTX1 language models as PredictModel.kt."""
import math
import re
from struct import Struct

import numpy as np


_TOKEN = re.compile(r"[a-zа-яё]+(?:['-][a-zа-яё]+)*")
_HEADERS = Struct(">4sIIIf")
_INTEGER = Struct(">I")
_LENGTH = Struct(">H")
# Chat openings are under-represented in the parallel corpus.
_OPENINGS = {
    "привет": "как дела", "здравствуй": "как у тебя дела",
    "здравствуйте": "подскажите пожалуйста", "доброе": "утро", "добрый": "день",
    "спасибо": "за помощь", "большое спасибо": "за помощь",
    "как": "у тебя дела", "как у": "тебя дела", "если": "будет время",
    "как у тебя": "дела", "как дела": "что нового", "до скорой": "встречи",
    "давай": "созвонимся завтра", "мне": "нужно уточнить",
    "hello": "how are you", "hi": "how are you", "how": "are you",
    "thank": "you very much", "thanks": "for your help",
    "could": "you please", "let": "me know", "please": "let me know",
    "how are": "you", "how are you": "doing today", "have a": "nice day",
}


def tokens(text):
    fragment = re.split(r"[.!?\r\n]", text[-320:])[-1]
    return _TOKEN.findall(fragment.lower().replace("’", "'"))[-3:]


class Language:
    """Shared immutable weights. Inference does not retain text or probabilities."""

    def __init__(self, path):
        blob = path.read_bytes()
        if len(blob) < _HEADERS.size:
            raise ValueError("Invalid LAD1 model")
        magic, n, m, d, self.scale = _HEADERS.unpack_from(blob)
        if (magic != b"LAD1" or not 1 <= m <= n <= 16384 or not 1 <= d <= 256
                or not math.isfinite(self.scale)):
            raise ValueError("Invalid LAD1 parameters")
        cursor = _HEADERS.size

        def read(count):
            nonlocal cursor
            start = cursor
            cursor += count
            if cursor > len(blob):
                raise ValueError("Truncated LAD1 data")
            return start

        def array(count, kind):
            dtype = np.dtype(kind)
            return np.frombuffer(blob, dtype, count, offset=read(count * dtype.itemsize))

        def number():
            return _INTEGER.unpack_from(blob, read(4))[0]

        def word():
            size = _LENGTH.unpack_from(blob, read(2))[0]
            start = read(size)
            return blob[start:cursor].decode("utf8")

        self.n = n
        self.words = [word() for _ in range(n)]
        self.previous = array((n+1)*d, "i1").reshape(-1, d)
        self.last = array((n+1)*d, "i1").reshape(-1, d)
        self.output = array(m*d, "i1").reshape(m, d)
        self.bias = array(m, ">f4").astype(np.float32)
        self.prior = array(m, ">f4").astype(np.float32)
        self.offsets = []
        self.blob = blob
        for _ in range(n + 1):
            count = blob[read(1)]
            self.offsets.append((count, read(count * 6)))
        self.suffix = []
        if cursor < len(blob):
            if number() != 0x43545831:
                raise ValueError("Invalid CTX1 model")
            count = number()
            if not n <= count <= 65534:
                raise ValueError("Invalid CTX1 vocabulary")
            self.words.extend(word() for _ in range(count - n))
            self.prior = array(count, ">f4").astype(np.float32)
            for limit in (32, 12, 8):
                rows, size = number(), number()
                if rows > 2_000_000 or size > 4_000_000:
                    raise ValueError("Invalid CTX1 table")
                table = array(rows, [("key", ">u8"), ("size", "u1")])
                off = np.zeros(rows + 1, np.uint32)
                np.cumsum(table["size"], out=off[1:])
                if off[-1] != size or np.any(table["size"] > limit):
                    raise ValueError("Invalid CTX1 directory")
                values = array(size, [("id", ">u2"), ("weight", ">i2")])
                self.suffix.append((table["key"].astype(np.int64), off, values))
        if cursor != len(blob):
            raise ValueError("Trailing model data")
        self.ids = {value: i for i, value in enumerate(self.words)}
        for i, value in enumerate(self.words):
            if "ё" in value:
                self.ids.setdefault(value.replace("ё", "е"), i)

    def predict(self, context):
        words = tokens(context)
        ids = [self.ids.get(w, -1) for w in reversed(words)]
        last, prev = (ids + [-1, -1])[:2]
        last = last if 0 <= last < self.n else self.n
        prev = prev if 0 <= prev < self.n else self.n
        hidden = np.clip(self.previous[prev].astype(np.int32) + self.last[last], 0, 127)
        raw = .83 * ((self.output @ hidden) * self.scale + self.bias)
        count, pos = self.offsets[last]
        pairs = np.frombuffer(self.blob, [("idx", ">u2"), ("n", ">u4")], count, pos)
        if np.any(pairs["idx"] >= len(raw)):
            raise ValueError("Invalid bigram")
        raw[pairs["idx"]] += .55 * np.log1p(pairs["n"])
        probs = np.zeros(len(self.words), np.float64)
        probs[:len(raw)] = np.exp(raw - raw.max())
        mass = probs.sum()
        key = 0
        for depth, (keys, off, values) in enumerate(self.suffix):
            if depth == len(ids) and depth:
                part = 65535
            elif depth >= len(ids) or ids[depth] < 0:
                break
            else:
                part = ids[depth] + 1
            key |= part << (depth*16)
            j = np.searchsorted(keys, key)
            if j == len(keys) or keys[j] != key:
                continue
            row = values[off[j]:off[j+1]]
            if np.any(row["id"] >= len(probs)):
                raise ValueError("Invalid CTX1 target")
            delta = np.exp(row["weight"] / 1024.) * mass
            probs[row["id"]] += delta
            mass += delta.sum()
        return probs / mass

    def relevance(self, context):
        if not tokens(context):
            return None
        probs = self.predict(context)

        def score(word):
            idx = self.ids.get(word.lower())
            if idx is None or idx >= len(self.prior) or not probs[idx]:
                return 0.
            logp = math.log(probs[idx])
            lift = max(-3., min(4., logp - self.prior[idx]))
            return .55 * lift + .72 * max(0., logp + 6.)
        return score

    def continuation(self, context, boost):
        """Greedy, short, optional phrase with a confidence floor per next word."""
        seen = tokens(context)
        if not seen:
            return ""
        if seen[-2:] in (["name", "is"], ["меня", "зовут"]):
            return ""
        opening = _OPENINGS.get(" ".join(seen))
        if opening:
            return opening
        phrase = []
        for _ in range(3):
            probs = self.predict(context)
            best = np.argpartition(-probs, min(11, len(probs)-1))[:12]
            best = [i for i in best if self.words[i] not in seen[-2:]
                    and self.words[i] not in ("tom", "mary", "том", "тома", "томом", "мэри")
                    and probs[i] > .022]
            if not best:
                break
            idx = max(best, key=lambda j: probs[j] * (1 + boost(self.words[j])))
            next_word = self.words[idx]
            seen.append(next_word)
            phrase.append(next_word)
            context += " " + next_word
            if len(phrase) >= 2 and probs[idx] < .12:
                break
        while phrase and phrase[-1] in ("в", "с", "на", "по", "и", "a", "the", "of", "to", "in", "and"):
            phrase.pop()
        return " ".join(phrase)
