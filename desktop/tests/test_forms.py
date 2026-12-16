"""Independent KLX1 fixtures and complete gesture tests using the shipped SwipeNet."""
import gc
from pathlib import Path
import struct
import tempfile
import unittest

import numpy as np

from lad.assets import PREDICT
from lad.forms import FormIndex
from lad.swipe import Swipe


def keyboard(language):
    rows = ("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю") if language == "ru" else (
        "qwertyuiop", "asdfghjkl'", "zxcvbnm")
    width = len(rows[0])
    centers = {"ё": (0, -1.2)} if language == "ru" else {}
    for row, line in enumerate(rows):
        side = 1.3 if row == 2 else 0
        for i, letter in enumerate(line):
            centers[letter] = ((i + side + .5) * width / (len(line) + 2 * side) - .5, row * 1.2)
    return centers


def index(language, records):
    """Small hand-written packer. Only the marked records need realistic signatures."""
    alphabet = "абвгдежзийклмнопрстуфхцчшщъыьэюяё-" if language == "ru" else "abcdefghijklmnopqrstuvwxyz'-"
    n = len(alphabet)
    buckets = [[] for _ in range(n * n)]
    for word, count, shape in records:
        spelling = word.replace("ё", "е")
        edge = alphabet.index(spelling[0]) * n + alphabet.index(spelling[-1])
        buckets[edge].append((word, count, shape))
    boundaries, offsets, signatures, blob = [0], [], [], bytearray()
    for bucket in buckets:
        for word, count, shape in sorted(bucket):
            offsets.append(len(blob))
            signatures.append(shape)
            blob.extend(struct.pack("<BH", len(word), count))
            blob.extend(map(alphabet.index, word))
        boundaries.append(len(offsets))
    header = struct.pack("<4sIII", b"KLX1", n, len(offsets), len(blob))
    return header + np.array(boundaries + signatures + offsets, dtype="<u4").tobytes() + blob


class FormTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.addCleanup(gc.collect)
        self.folder = Path(tmp.name)
        (self.folder / "swipe.bin").write_bytes((PREDICT / "swipe.bin").read_bytes())

    def decoder(self, language, entries, base=""):
        (self.folder / (language + ".klx")).write_bytes(index(language, entries))
        common = "язык" if language == "ru" else "query"
        (self.folder / (language + ".tsv")).write_text(base or f"{common}\t1\n", encoding="utf-8")
        return Swipe(self.folder, language)

    def test_russian_aliases_and_inflections(self):
        decoder = self.decoder("ru", [("ёжиками", 420, 0), ("по-дружески", 240, 0)])
        keys = keyboard("ru")
        for gesture, expected in [("ёжиками", "ёжиками"), ("ежиками", "ёжиками"),
                                  ("подружески", "по-дружески")]:
            self.assertEqual(decoder.decode([keys[c] for c in gesture], keys)[0], expected)

    def test_english_contraction_and_known_competitor(self):
        decoder = self.decoder("en", [("shouldn't", 510, 0), ("helo", 1, 0)], "hello\t40000\n")
        keys = keyboard("en")
        self.assertEqual(decoder.decode([keys[c] for c in "shouldnt"], keys)[0], "shouldn't")
        # The same continuous path can spell both words. Preserve frequency ordering.
        self.assertEqual(decoder.decode([keys[c] for c in "helo"], keys)[:2], ["hello", "helo"])

    def test_large_bucket_is_bounded_and_mapped(self):
        # All paths except the wanted one have a deliberately impossible length.
        entries = [("q" + a + b + "p", 9, 255) for a in "abcdefghijklmnopqrst"
                   for b in "abcdefghijklmno"]
        entries += [("qup", 12, 18), ("open", 20000, 18)]
        decoder = self.decoder("en", entries)
        mapped = decoder.forms
        self.assertFalse(mapped.shapes.flags.writeable)
        self.assertTrue(mapped.blob.readonly)
        keys = keyboard("en")
        trace = np.linspace(keys["q"], keys["p"], 32, dtype=np.float32)
        candidates = mapped.candidates(trace, 9.0, keys)
        self.assertEqual(len(candidates), 256)
        self.assertIn(("qup", 12), candidates)
        self.assertNotIn(("open", 20000), candidates)

    def test_invalid_data(self):
        raw = index("en", [("item", 1, 0)])
        for i, data in enumerate((raw[:12], b"bad!" + raw[4:], raw[:-1], raw + b"\0")):
            path = self.folder / f"broken{i}.klx"
            path.write_bytes(data)
            with self.assertRaises(ValueError):
                FormIndex(path, "en")
        path = self.folder / "bad-letter.klx"
        path.write_bytes(raw[:-1] + b"\xff")
        with self.assertRaises(ValueError):
            FormIndex(path, "en")._word(0)
