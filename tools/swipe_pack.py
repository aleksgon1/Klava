"""Build sorted, memory-mappable KLX1 dictionaries for gesture and key input.

Run after the two source generators, passing their output directory. The original
frequency lists are retained for fast initial suggestions and old gesture priors.
"""
import argparse
import hashlib
from pathlib import Path
import re
import struct

import numpy as np
from swipe_chat import entries

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/predict"
ABC = {"ru": "абвгдежзийклмнопрстуфхцчшщъыьэюяё-", "en": "abcdefghijklmnopqrstuvwxyz'-"}
ROWS = {"ru": ("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"),
        "en": ("qwertyuiop", "asdfghjkl'", "zxcvbnm")}


def read(path):
    with path.open(encoding="utf-8") as f:
        for line in f:
            word, count = line.rstrip().split("\t")
            yield word, int(count)


def shapes(code, keys):
    """Four arc-length samples of a canonical layout, 6 bits apiece, plus length."""
    rows = ROWS[code]
    width = len(rows[0])
    grid = np.zeros((256, 2), dtype=np.float32)
    for row, chars in enumerate(rows):
        side = 1.3 if row == 2 else 0
        for col, letter in enumerate(chars):
            grid[ord(letter)-ord("а" if code == "ru" else "a")] = (
                (col + side + .5)*width / (len(chars) + 2*side) - .5, row * 1.2)
    sample = np.array([6, 12, 19, 25], dtype=np.float32) / 31
    ids = np.arange(len(keys))
    data = np.array([w.ljust(24, w[-1]) for w in keys], dtype="U24").view(np.uint32).reshape(-1, 24)
    points = grid[data - ord("а" if code == "ru" else "a")]
    dist = np.zeros(points.shape[:2], dtype=np.float32)
    dist[:, 1:] = np.sqrt(np.square(np.diff(points, axis=1)).sum(2)).cumsum(1)
    length = dist[:, -1]
    sig = (length * 2 + .5).clip(0, 255).astype("<u4")
    for i, ratio in enumerate(sample):
        target = length * ratio
        low = (dist[:, 1:-1] < target[:, None]).sum(axis=1)
        t = (target - dist[ids, low]) / np.maximum(1e-5, dist[ids, low+1] - dist[ids, low])
        xy = points[ids, low]*(1-t[:, None]) + points[ids, low+1]*t[:, None]
        x = (xy[:, 0]*15/(width-1)+.5).clip(0, 15).astype("<u4")
        y = (xy[:, 1]*3/2.4+.5).clip(0, 3).astype("<u4")
        sig |= (x + y*16) << (8+6*i)
    return sig.tobytes()


def pack(code, folder, export=None):
    abc = ABC[code]
    encode = {c: i for i, c in enumerate(abc)}
    simple = re.compile("[а-яё]+(?:-[а-яё]+)?" if code == "ru" else "[a-z]+(?:['-][a-z]+){0,2}")
    def canonical(w):
        return w.replace("ё", "е")
    def trace(w):
        return canonical(w).replace("-", "").replace("'", "")
    common = dict(read(ASSETS / (code+".tsv")))
    for w, value in read(ASSETS / (code+".extra.tsv")):
        common.setdefault(w, value)
    extra = {}
    def add(w, freq):
        if 2 <= len(w) <= 24 and simple.fullmatch(w) and freq > 0:
            extra[w] = max(extra.get(w, 0), min(65535, freq))
    path = folder / (code+".tsv")
    for w, value in read(path):
        add(w, value)
    if code == "en" and (folder / "en.apostrophes.tsv").is_file():
        for w, value in read(folder / "en.apostrophes.tsv"):
            add(w, value)
    for w, value in entries(code):
        add(w, value)
    for w, value in common.items():
        if "'" in w or "-" in w:
            add(w, value)
        elif w in extra:
            if extra[w] <= value or extra[w] < 500:
                del extra[w]  # Never index unchanged base entries twice.
    # Prefer one correctly spelled Russian variant in the long tail.
    for w in list(extra) if code == "ru" else ():
        if "ё" in w and canonical(w) in extra and extra[canonical(w)] < 15:
            del extra[canonical(w)]
    bins = [[] for _ in range(len(abc)**2)]
    for w in extra:
        key = canonical(w)
        bins[encode[key[0]]*len(abc)+encode[key[-1]]].append(w)
    path = ASSETS / (code+".klx")
    total = len(extra)
    boundaries, blobs = [0], bytearray()
    offsets, signatures = bytearray(), bytearray()
    for bucket in bins:
        bucket.sort(key=canonical)
        for start in range(0, len(bucket), 16000):
            part = bucket[start:start+16000]
            signatures.extend(shapes(code, [trace(w) for w in part]))
        for w in bucket:
            offsets.extend(struct.pack("<I", len(blobs)))
            blobs.extend(struct.pack("<BH", len(w), extra[w]))
            blobs.extend(encode[c] for c in w)
        boundaries.append(boundaries[-1]+len(bucket))
        bucket.clear()
    assert len(signatures) == len(offsets) == 4*total
    temporary = path.with_suffix(".klx.tmp")
    with temporary.open("wb") as f:
        f.write(struct.pack("<4sIII", b"KLX1", len(abc), total, len(blobs)))
        f.write(np.array(boundaries, dtype="<u4").tobytes())
        f.write(signatures)
        f.write(offsets)
        f.write(blobs)
    temporary.replace(path)
    duplicates = sum(w in common for w in extra)
    print(code, "base", len(common), "extension", total, "overlap", duplicates,
          "unique", len(common)+total-duplicates, "bytes", path.stat().st_size, flush=True)
    if export:
        export.mkdir(parents=True, exist_ok=True)
        for w, weight in common.items():
            extra[w] = max(extra.get(w, 0), weight)
        assert len(extra) == len(common) + total - duplicates
        with (export / (code+".tsv")).open("w", encoding="utf-8", newline="\n") as out:
            for w in sorted(extra):
                out.write(f"{w}\t{extra[w]}\n")


def update_checksums():
    path = ASSETS / "SHA256SUMS"
    files = sorted(p for p in ASSETS.iterdir() if p.is_file() and p != path)
    with path.open("w", encoding="ascii", newline="\n") as out:
        for asset in files:
            with asset.open("rb") as f:
                out.write(hashlib.file_digest(f, "sha256").hexdigest()+"  "+asset.name+"\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="directory of ru.tsv and en.tsv")
    parser.add_argument("--language", choices=ABC)
    parser.add_argument("--export", type=Path, help="also write complete UTF-8 lists")
    args = parser.parse_args()
    if args.export and args.export.resolve() in (args.folder.resolve(), ASSETS.resolve()):
        parser.error("export must be separate from both source and asset directories")
    for code in ([args.language] if args.language else ABC):
        pack(code, args.folder, args.export)
    update_checksums()
