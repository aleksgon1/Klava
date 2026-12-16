"""Build the offline 2- to 4-gram extension to the LAD1 neural network."""
import argparse
import bz2
from collections import Counter
import hashlib
import io
from pathlib import Path
import random
import re
import struct

import numpy as np


TOOLS = Path(__file__).resolve().parent
DST = TOOLS.parent / 'app/src/main/assets/predict'
SRC = TOOLS / 'predict_source'
LANGS = {'ru': 'rus', 'en': 'eng'}
URL = 'https://downloads.tatoeba.org/exports/per_language/{0}/{0}_sentences_detailed.tsv.bz2'
HASH = {
    'ru': '181b90d39926bc991fb90c8cb616e09fb6f8d0157e5190d653752af0e59515e2',
    'en': 'e6e5569bfd078aed816ad7670333e4241b59373014a39783a347d232e7b4d7f3',
}
NOTICE = """Context statistics for next-word suggestions, Klavdia.
Derived from Tatoeba sentence exports, 12 December 2026.
Contributors to Tatoeba (https://tatoeba.org/en/downloads).
CC BY 2.0 FR https://creativecommons.org/licenses/by/2.0/fr/
Additional CC0 1.0 material https://creativecommons.org/publicdomain/zero/1.0/
Sentences were filtered, tokenized, deduplicated and aggregated into word
and phrase continuation counts. No full sentence corpus is bundled.
Original files and contributor usernames by language follow.
"""


def base(blob):
    """Reading existing models allows rebuilding the extension independently."""
    file = io.BytesIO(blob)
    magic, ins, outs, dimension, _ = struct.unpack('>4sIIIf', file.read(20))
    assert magic == b'LAD1'
    words = [file.read(int.from_bytes(file.read(2), 'big')).decode() for _ in range(ins)]
    file.seek((2 * (ins + 1) + outs) * dimension + outs * 8, 1)
    for _ in range(ins + 1):
        file.seek(file.read(1)[0] * 6, 1)
    length = file.tell()
    if file.read(4) not in (b'', b'CTX1'):
        raise ValueError('Unknown extension format')
    return words, blob[:length]


def prepare(lang, directory):
    part = '[а-яё]' if lang == 'ru' else '[a-z]'
    token = re.compile(rf"{part}+(?:['-]{part}+)*")
    source = directory / (LANGS[lang] + '-full.bz2')
    digest = hashlib.sha256(source.read_bytes()).hexdigest()
    if digest != HASH[lang]:
        raise ValueError(f'{lang} expects the 12 December 2026 export. Received SHA256 {digest}.')
    print(lang, 'source', digest, flush=True)
    # Recreate the original split, including the tails after the hidden word.
    def tokens(line):
        return tuple(token.findall(line.split('\t')[2].lower().replace('’', "'")))
    def norm(row):
        return ' '.join(row).replace('ё', 'е')
    with bz2.open(SRC / (lang + '.bz2'), 'rt', encoding='utf8') as file:
        rows = list(dict.fromkeys(t for t in map(tokens, file) if 2 <= len(t) <= 32))
    random.Random(87403).shuffle(rows)
    cases = (TOOLS / ('predict_test_' + lang + '.tsv')).read_text('utf8').splitlines()
    assert len(cases) == 500
    for case, row in zip(cases, rows):
        assert row[:len(case.split())] == tuple(case.split())
    exclude = {norm(case.split()) for case in cases} | {norm(row) for row in rows[:500]}
    seen = {norm(row) for row in rows}
    assert not any(norm(row) in exclude for row in rows[500:])
    # Both the test sentences and the original CC0 training sentences stay
    # out of the extra dialogue evaluation. Use questions with direct address.
    question = set(('ты вы тебя вас тебе вам твой ваш' if lang == 'ru'
                    else "you your you're you've you'll yours").split())
    rng = random.Random(23149)
    authors, held = set(), []
    upper = Counter()
    lower = Counter()
    exact_token = re.compile(token.pattern, re.IGNORECASE)
    known = {line.split('\t')[0] for line in (DST / (lang + '.tsv')).read_text('utf8').splitlines()}
    train = []
    with bz2.open(source, 'rt', encoding='utf8') as file:
        for line in file:
            row = tokens(line)
            if not 2 <= len(row) <= 32:
                continue
            text = norm(row)
            if text in exclude or text in seen:
                continue
            seen.add(text)
            fields = line.rstrip().split('\t')
            if len(fields) >= 4 and fields[3] != r'\N':
                authors.add(fields[3])
            if (3 <= len(row) <= 9 and '?' in fields[2] and question.intersection(row)
                    and rng.random() < .05 and len(held) < 1000):
                held.append(row)
                continue
            train.append(row)
            for raw in exact_token.findall(fields[2].replace('’', "'"))[1:]:
                word = raw.lower()
                if word not in known and 3 <= len(word) <= 22 and word.isalpha():
                    if raw == word:
                        lower[word] += 1
                    else:
                        upper[word] += 1
    train.extend(rows[500:])
    assert len(held) == 1000
    # Reject whole-sentence overlap after punctuation, case and ё folding.
    exclude.update(norm(t) for t in held)
    assert not any(norm(t) in exclude for t in train)
    print(lang, 'train', len(train), 'questions', len(held), 'authors', len(authors), flush=True)
    tests = []
    for row in held:
        pos = rng.randrange(1, len(row))
        tests.append(' '.join(row[:pos]) + '\t' + row[pos])
    (directory / (lang + '.questions')).write_text('\n'.join(tests) + '\n', 'utf8', newline='\n')
    (directory / (lang + '.authors')).write_text('\n'.join(sorted(authors)), 'utf8', newline='\n')
    # Require repeated evidence inside the sentence. Drop proper names,
    # mixed-case tokens and candidates never confirmed in lowercase.
    counts = Counter(w for row in train for w in row if w in lower)
    extra = [(w, n) for w, n in counts.most_common() if n >= 3 and lower[w] >= 2
             and lower[w] >= 4 * upper[w]]
    print(lang, 'extra', len(extra), flush=True)
    lines = [f'{w}\t{min(128, round(16 * np.sqrt(n)))}\n' for w, n in extra[:60000]]
    (directory / (lang + '.extra.tsv')).write_text(''.join(lines), 'utf8', newline='\n')
    words, _ = base((DST / (lang + '.bin')).read_bytes())
    for line in (DST / (lang + '.tsv')).read_text('utf8').splitlines():
        words.append(line.split('\t')[0])
    words = list(dict.fromkeys(words + [w for w, _ in extra]))[:65534]
    assert len(words) < 65535
    indices = {word: i + 1 for i, word in enumerate(words)}
    indices[''] = 65535
    stream = np.fromiter((indices.get(w, 0) for row in train for w in ('', *row)), np.uint16)
    np.save(directory / (lang + '.npy'), stream)
    (directory / (lang + '.vocab')).write_text('\n'.join(words), 'utf8', newline='\n')


def export(lang, directory):
    words = (directory / (lang + '.vocab')).read_text('utf8').splitlines()
    tokens = np.load(directory / (lang + '.npy'))
    path = DST / (lang + '.bin')
    old, core = base(path.read_bytes())
    assert words[:len(old)] == old
    (directory / (lang + '.original')).write_bytes(core)
    file = io.BytesIO(core)
    file.seek(0, 2)
    file.write(struct.pack('>4sI', b'CTX1', len(words)))
    for word in words[len(old):]:
        raw = word.encode()
        file.write(struct.pack('>H', len(raw)) + raw)
    unigram = np.bincount(tokens, minlength=len(words) + 1)[1:len(words)+1] + .2
    file.write(np.log(unigram / unigram.sum()).astype('>f4').tobytes())
    # The least significant 16 bits are the target. Multi-word keys use
    # chronological word order. Zero denotes OOV. 65535 is the beginning
    # marker, allowed only as the leftmost context before one or two words.
    packed = tokens.astype(np.uint64)
    valid = (tokens > 0) & (tokens != 65535)
    for depth, cap, minimum in ((1, 32, 2), (2, 12, 2), (3, 8, 3)):
        packed = packed[1:] | (tokens[:-depth].astype(np.uint64) << (16 * depth))
        valid = valid[1:]
        eligible = valid & (tokens[:-depth] > 0)
        valid = eligible & (tokens[:-depth] != 65535)
        sequences, counts = np.unique(packed[valid if depth == 1 else eligible], return_counts=True)
        keys, group, types = np.unique(sequences >> 16, return_inverse=True, return_counts=True)
        keep = counts >= minimum
        indices = np.flatnonzero(keep)
        indices = indices[np.lexsort((-counts[indices], group[indices]))]
        survived = np.bincount(group[indices], minlength=len(keys))
        slots = np.arange(len(indices)) - np.repeat(np.cumsum(survived) - survived, survived)
        indices = indices[slots < cap]
        active = survived > 0
        lengths = np.minimum(survived[active], cap)
        # Concentration of the lower-order distribution scales with the
        # number of distinct continuations, even after pruning.
        weights = (counts[indices] - .5) / np.maximum(2., .8 * types[group[indices]])
        context = np.empty(active.sum(), [('key', '>u8'), ('length', 'u1')])
        context['key'] = keys[active]
        context['length'] = lengths
        pairs = np.empty(len(indices), [('word', '>u2'), ('weight', '>i2')])
        pairs['word'] = (sequences[indices] & 65535) - 1
        pairs['weight'] = np.rint(np.log(weights) * 1024)
        file.write(struct.pack('>II', len(context), len(pairs)))
        file.write(context.tobytes())
        file.write(pairs.tobytes())
        print(lang, depth, 'keys', len(context), 'pairs', len(pairs), flush=True)
    path.write_bytes(file.getvalue())
    extra = lang + '.extra.tsv'
    (DST / extra).write_bytes((directory / extra).read_bytes())
    print(lang, 'bytes', path.stat().st_size, flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--language', choices=list(LANGS))
    parser.add_argument('--stage', choices=['prepare', 'export', 'all'], default='all')
    args = parser.parse_args()
    for language in ([args.language] if args.language else LANGS):
        if args.stage != 'export':
            prepare(language, args.directory)
        if args.stage != 'prepare':
            export(language, args.directory)
    if all((args.directory / (lang + '.authors')).exists() for lang in LANGS):
        lines = [NOTICE]
        for lang, code in LANGS.items():
            lines.extend(['', URL.format(code), HASH[lang], (args.directory / (lang + '.authors')).read_text('utf8')])
        (DST / 'context_AUTHORS.txt').write_text('\n'.join(lines) + '\n', 'utf8', newline='\n')
    if args.stage != 'prepare':
        sums = [f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n'
                for p in sorted(DST.iterdir()) if p.is_file() and p.name != 'SHA256SUMS']
        (DST / 'SHA256SUMS').write_text(''.join(sums), 'utf8', newline='\n')
