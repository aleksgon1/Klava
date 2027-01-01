"""Build USG1 frequency tables from the pinned Russian and English wordfreq files.

Requires Python 3.11+ and msgpack. Run from the repository root:
python tools/usage_pack.py path/to/large_ru.msgpack.gz path/to/large_en.msgpack.gz
"""
import argparse
import gzip
import hashlib
from pathlib import Path
import struct

import msgpack


ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/predict"
SHA256 = {
    "ru": "0440613cc765c14a20fb9483225f2fec4d85e66672809076bcec9b29119f9b43",
    "en": "dffae8066b78dce0a6667cf5f58e567054f902674667090a7ac8a8a44628b05c",
}


def frequencies(path, language):
    with path.open("rb") as source:
        if hashlib.file_digest(source, "sha256").hexdigest() != SHA256[language]:
            raise ValueError(f"Unexpected wordfreq file for {language}: {path}")
    with gzip.open(path, "rb") as source:
        header, *buckets = msgpack.load(source, raw=False)
    if header != {"format": "cB", "version": 1}:
        raise ValueError(f"Unsupported wordfreq format in {path}")
    # Bucket i represents Zipf 9.00 - i/100. Store round(Zipf * 25), ties up.
    return {word: (900 - i + 2) // 4 for i, bucket in enumerate(buckets) for word in bucket}


def pack(language, path):
    table = frequencies(path, language)
    words = set()
    for suffix in (".tsv", ".extra.tsv"):
        with (ASSETS / (language + suffix)).open(encoding="utf-8") as source:
            for line in source:
                word, _ = line.split("\t")
                words.add(word)

    # Kotlin's sorted().toTypedArray().contentHashCode() uses UTF-16 code units
    # for both ordering and String.hashCode(), then combines the hashes from 1.
    checksum = 1
    weights = bytearray()
    for word in sorted(words, key=lambda w: w.encode("utf-16-be")):
        h = 0
        for (unit,) in struct.iter_unpack(">H", word.encode("utf-16-be")):
            h = (31 * h + unit) & 0xffffffff
        checksum = (31 * checksum + h) & 0xffffffff
        weight = table.get(word, 0)
        if not weight and "ё" in word:
            weight = table.get(word.replace("ё", "е"), 0)
        weights.append(weight)

    output = ASSETS / (language + ".usage")
    output.write_bytes(struct.pack(">4sI", b"USG1", checksum) + weights)
    print(f"{output.name}: {len(words) - weights.count(0)}/{len(words)} matched, hash {checksum:08x}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ru", type=Path, help="Russian wordfreq large_ru.msgpack.gz")
    parser.add_argument("en", type=Path, help="English wordfreq large_en.msgpack.gz")
    args = parser.parse_args()
    pack("ru", args.ru)
    pack("en", args.en)
    manifest = ASSETS / "SHA256SUMS"
    with manifest.open("w", encoding="ascii", newline="\n") as output:
        for asset in sorted(ASSETS.iterdir()):
            if asset.is_file() and asset != manifest:
                with asset.open("rb") as f:
                    print(hashlib.file_digest(f, "sha256").hexdigest(), asset.name, sep="  ", file=output)
