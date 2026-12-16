"""Build Russian swipe frequencies using only public data, without network access.

See RU-SOURCES.md for attribution, the adaptation license and dependencies.
The intermediate TSV is an input for the compact swipe dictionary, not part
of the application package.
"""
import argparse
import gzip
import hashlib
import re
from collections import defaultdict
from importlib.metadata import distribution, version
from itertools import groupby
from operator import itemgetter
from pathlib import Path

import msgpack
import pymorphy3_dicts_ru
from pymorphy3.opencorpora_dict.wrapper import Dictionary

from modern_ru import modern_forms

ALPHA = re.compile(r"[а-яё]{2,24}")
REPEAT = re.compile(r"(.)\1{3}")
OC = "ae4381a9d6e4e636309ac1a242e480a9470a05723f6673d5fcc3fcf293aa8a9e"
WF = "0440613cc765c14a20fb9483225f2fec4d85e66672809076bcec9b29119f9b43"
# Linguistic categories from the pinned OpenCorpora grammeme table.
REJECT = frozenset("Abbr Init Erro Hypo Dist Surn Patr Orgn Name Trad".split())
RARE = frozenset("Arch PRTF PRTS COMP".split())
INFORMAL = frozenset("Infr Slng".split())


def verify(path, expected):
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError("Unexpected source file " + path.name)


def frequencies(path=None):
    """Read public wordfreq centibel buckets directly to avoid tokenizing forms."""
    if not path:
        path = Path(distribution("wordfreq").locate_file("wordfreq/data/large_ru.msgpack.gz"))
    verify(path, WF)
    with gzip.open(path, "rb") as src:
        header, *buckets = msgpack.load(src, raw=False)
    if header != {"format": "cB", "version": 1}:
        raise ValueError("Unsupported frequency table")
    return {w: 900 - i for i, words in enumerate(buckets) for w in words
            if ALPHA.fullmatch(w)}


def zipf100(word, table):
    """Include e-for-ё spelling counts, retaining the canonical ё in output."""
    score = table.get(word, 0)
    return max(score, table.get(word.replace("ё", "е"), 0)) if "ё" in word else score


def weight(z, lemma_z, kind):
    # 15+ for attested words with Zipf >= 2.30, bounded to protect common words.
    if z >= 230:
        return min(400, round(15 * 2 ** ((z - 230) / 45)))
    if z:
        return max(6, min(14, 6 + (z - 100) * 9 // 130))
    if kind == 1:
        return 1
    return min(5, 2 + (lemma_z >= 200) + (lemma_z >= 300) + (kind == 3))


def corpus(freq):
    if version("pymorphy3-dicts-ru") != "2.4.417150.4580142":
        raise ValueError("Unexpected OpenCorpora package")
    root = Path(pymorphy3_dicts_ru.get_path())
    verify(root / "words.dawg", OC)
    dictionary = Dictionary(str(root))
    # Each key appears contiguously in the DAWG. Retain the strongest accepted
    # analysis when a word has several parses, including homonyms of names.
    for word, readings in groupby(dictionary.iter_known_words(), itemgetter(0)):
        if not ALPHA.fullmatch(word) or REPEAT.search(word):
            continue
        z = zipf100(word, freq)
        best = 0
        for _, tag, lemma, _, _ in readings:
            grammar = tag.grammemes
            if not REJECT.isdisjoint(grammar):
                continue
            if "Geox" in grammar and (z < 250 or len(word) < 3):
                continue
            kind = (1 if not RARE.isdisjoint(grammar) else
                    3 if not INFORMAL.isdisjoint(grammar) else 2)
            best = max(best, weight(z, zipf100(lemma, freq), kind))
            if z:
                break
        if best:
            yield word, best


def build(dest, freq):
    custom = modern_forms()
    if any(not ALPHA.fullmatch(w) or not 1 <= n <= 400 for w, n in custom.items()):
        raise ValueError("Malformed supplement")
    print("Supplement", len(custom), flush=True)
    by_weight = defaultdict(list)
    n = 0
    for word, priority in corpus(freq):
        by_weight[max(priority, custom.pop(word, 0))].append(word)
        n += 1
    print("Morphology", n, "extra supplement", len(custom), flush=True)
    for word, priority in custom.items():
        by_weight[priority].append(word)
    dest.parent.mkdir(parents=True, exist_ok=True)
    with dest.open("w", encoding="utf-8", newline="\n") as file:
        for priority in sorted(by_weight, reverse=True):
            words = by_weight[priority]
            words.sort()
            file.writelines(f"{w}\t{priority}\n" for w in words)
    for lo, hi in [(1, 1), (2, 5), (6, 14), (15, 400)]:
        print(lo, hi, sum(len(v) for k, v in by_weight.items() if lo <= k <= hi))
    print(dest.name, sum(map(len, by_weight.values())), hashlib.sha256(dest.read_bytes()).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, nargs="?", default=Path("ru.tsv"))
    parser.add_argument("--wordfreq", type=Path, help="Path to pinned large_ru.msgpack.gz")
    args = parser.parse_args()
    build(args.output, frequencies(args.wordfreq))
