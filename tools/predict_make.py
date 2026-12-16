"""Build the two independent on-device next-word models and dictionaries offline.

Run from the repository root with CPython 3.12 and numpy. All training inputs are
provided separately in tools/predict_source, outside the Android resources.
"""
import os
os.environ["OPENBLAS_NUM_THREADS"] = "1"
import bz2
import hashlib
import math
import random
import re
import shutil
import struct
import xml.etree.ElementTree as et
from pathlib import Path
from collections import Counter, defaultdict

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "tools" / "predict_source"
DST = ROOT / "app" / "src" / "main" / "assets" / "predict"
DST.mkdir(exist_ok=True, parents=True)
SEED, IN, OUT, DIM = 87403, 4096, 1536, 48

# Small in-house supplement for technical, mobile and conversational vocabulary.
EXTRA = {
    "ru": """привет спасибо пожалуйста сегодня завтра встреча доброе утро добрый день вечер
    ладно люблю хорошо давай дела как здорово нормально окей созвонимся договорились
    получил письмо которое отправили обновил роутер роутере настройки настройках
    клавиатура клавиатуре свайп сервер локально модель микрофон диктовка пароль код
    ёлка ёж ёжик ёлку ёлки ещё съесть подъезд подъехать объезд объект съёмка
    блядь блять пиздец чёрт хуй нахуй хрен ебать блин сука охуеть заебись
    день рождения счастья здоровья поздравляю отчёт проект документ работа
    спасибо отвечу напишу приду нужно будет сделать сроки задача завтра созвон
    отправлю файл оплату презентация коллеги документы работе""",
    "en": """hi thanks please today tomorrow meeting hello world monday morning evening night
    love great okay got mail sent router settings update server microphone
    keyboard swipe offline birthday happy congratulations regards office project
    fuck shit fucking bitch damn bullshit asshole shitty don’t i’m i'm don't we'll
    you're let's it's isn't aren't can't won't that's i've they'll don't we're haven't
    wi-fi e-mail android phone message minutes send report deadline payment team
    documents tomorrow call later evening file meeting report task please""",
}


def emoji():
    keys = defaultdict(dict)
    for file in sorted(SRC.glob("*.xml")):
        for node in et.parse(file).iter("annotation"):
            for word in (node.text or "").split(" | "):
                keys[node.attrib["cp"]][word.lower().replace("ё", "е")] = None
    labels = ["Смайлы", "Люди", "", "Природа", "Еда", "Места", "Занятия", "Вещи", "Знаки", "Флаги"]
    group = -1
    rows = []
    aliases = {"🎂": "день рождения днем рождения happy birthday торт",
               "❤️": "люблю любовь love сердце", "👍": "супер отлично good ok"}
    for line in (SRC / "emoji-test.txt").read_text("utf8").splitlines():
        if line.startswith("# group:"):
            group += 1
        if "; fully-qualified" not in line or not labels[group]:
            continue
        raw = line.split(";")[0]
        symbol = "".join(chr(int(code, 16)) for code in raw.split())
        info = " ".join(keys[symbol.replace("\ufe0f", "")])
        tone = any(0x1F3FB <= ord(ch) <= 0x1F3FF for ch in symbol)
        rows.append((group, tone, f"{symbol}\t{labels[group]}\t{aliases.get(symbol, '')} {info}\n"))
    rows.sort(key=lambda x: x[:2])
    (DST / "emoji.tsv").write_text("".join(x[-1] for x in rows), "utf8", newline="\n")
    print(len(rows), "emoji")


def corpus(lang):
    rng = random.Random(SEED)
    part = "[а-яё]" if lang == "ru" else "[a-z]"
    token = re.compile(rf"{part}+(?:['-]{part}+)*")
    vocab = Counter()
    for line in (SRC / (lang + ".txt")).read_text("utf8").splitlines():
        name, count = line.rsplit(" ", 1)
        if len(name) <= 30 and token.fullmatch(name):
            vocab[name] += int(count)
    for w in EXTRA[lang].replace("’", "'").split():
        vocab[w] = max(vocab[w], 12000)
    (DST / (lang + ".tsv")).write_text("".join(
        f"{name}\t{count}\n" for name, count in vocab.most_common()), "utf8", newline="\n")
    unique = {}
    for line in bz2.open(SRC / (lang + ".bz2"), "rt", encoding="utf8"):
        sentence = line.split("\t")[2].lower().replace("’", "'")
        tokens = tuple(token.findall(sentence))
        if 2 <= len(tokens) <= 32:
            unique[tokens] = None
    sentences = list(unique)
    rng.shuffle(sentences)
    # Test items are full withheld normalized sentences. Hide one random position
    # after the first token. Neither the sentence nor duplicates enter training.
    items = []
    used = set()
    for row in sentences[:500]:
        stop = rng.randrange(1, len(row))
        # A prefix plus its answer can also be a complete shorter sentence
        # (or a duplicate of another sampled case). Advance the hidden position
        # without looking at predictions until the test example is distinct.
        while stop + 1 < len(row) and (
            row[:stop + 1] in unique or row[:stop + 1] in used
        ):
            stop += 1
        used.add(row[:stop + 1])
        items.append((row[:stop], row[stop]))
    assert len(used) == 500 and not used.intersection(sentences[500:])
    (ROOT / "tools" / ("predict_test_" + lang + ".tsv")).write_text(
        "".join(" ".join(prefix) + "\t" + target + "\n" for prefix, target in items),
        "utf8", newline="\n")
    train = sentences[500:]
    print(lang, "dict", len(vocab), "train", len(train), "test", len(items), flush=True)
    return train, items


def train_model(lang):
    sentences, test = corpus(lang)
    rng = np.random.default_rng(SEED)
    words = Counter(w for s in sentences for w in s)
    names = [w for w, _ in words.most_common(IN)]
    vocab = {w: i for i, w in enumerate(names)}
    data = []
    bigrams = defaultdict(Counter)
    for row in sentences:
        a, b = IN, vocab.get(row[0], IN)
        for w in row[1:]:
            c = vocab.get(w, IN)
            if c < OUT:
                data.append((a, b, c))
                if b < IN:
                    bigrams[b][c] += 1
            a, b = b, c
    data = np.array(data, dtype=np.int32)
    # Two position-specific embeddings -> ReLU -> softmax. Adam with one
    # update per batch. Quantize only once, then test the exported integer path.
    logits0 = np.array([math.log(words[w]) for w in names[:OUT]], dtype=np.float32)
    logits0 -= logits0.mean()
    params = [(rng.standard_normal(shape) * .1).astype(np.float32) for shape in
              [(IN + 1, DIM), (IN + 1, DIM), (DIM, OUT)]] + [logits0.copy()]
    m = [np.zeros_like(x) for x in params]
    v = [np.zeros_like(x) for x in params]
    a, b, c, bias = params
    t = 0
    for epoch in range(5):
        rng.shuffle(data)
        for batch in range(0, len(data), 512):
            t += 1
            prev, last, answer = data[batch:batch + 512].T
            h = np.maximum(0, a[prev] + b[last])
            logits = h @ c + bias
            probs = np.exp(logits - logits.max(1, keepdims=True))
            probs /= probs.sum(1, keepdims=True)
            probs[np.arange(len(answer)), answer] -= 1
            probs /= len(answer)
            dh = (probs @ c.T) * (h > 0)
            grads = [np.zeros_like(a), np.zeros_like(b), h.T @ probs, probs.sum(0)]
            np.add.at(grads[0], prev, dh)
            np.add.at(grads[1], last, dh)
            lr = .013 * (1 - epoch * .13) * math.sqrt(1 - .999 ** t) / (1 - .9 ** t)
            for p, mom, var, g in zip(params, m, v, grads):
                mom *= .9
                mom += .1 * g
                var *= .999
                var += .001 * g * g
                p -= lr * mom / (np.sqrt(var) + 1e-8)
        print(lang, "epoch", epoch + 1, "pairs", len(data), flush=True)
    # Hidden activations are clipped to the positive signed-byte range.
    scale_h = max(np.abs(a).max(), np.abs(b).max()) / 105
    scale_o = np.abs(c).max() / 127

    def q(array, scale):
        return np.round(array / scale).clip(-127, 127).astype(np.int8)

    a, b, c = q(a, scale_h), q(b, scale_h), q(c, scale_o)
    coef = np.float32(scale_o * scale_h)
    gram = np.zeros((IN + 1, OUT), dtype=np.float32)
    for key, counts in bigrams.items():
        for item, freq in counts.most_common(20):
            gram[key, item] = freq
    # Write the complete model with its matching tokenizer. Text consists
    # entirely of BMP letters and ASCII punctuation, compatible with readUTF.
    with (DST / (lang + ".bin")).open("wb") as f:
        f.write(struct.pack(">4si i i f", b"LAD1", IN, OUT, DIM, coef))
        for w in names:
            raw = w.encode("utf8")
            f.write(struct.pack(">H", len(raw)) + raw)
        for weights in (a, b, c.T, bias.astype(">f4"), logits0.astype(">f4")):
            f.write(weights.tobytes())
        for counts in gram:
            idx = np.flatnonzero(counts)
            f.write(struct.pack(">B", len(idx)))
            for j in idx:
                f.write(struct.pack(">Hi", j, int(counts[j])))
    wins = np.zeros(4, dtype=int)
    changed = 0
    for prefix, target in test:
        x = vocab.get(prefix[-2], IN) if len(prefix) > 1 else IN
        y = vocab.get(prefix[-1], IN)
        h = np.clip(a[x].astype(np.int32) + b[y], 0, 127)
        logits = (h @ c.astype(np.int32)).astype(np.float32) * coef + bias
        bigram = np.log1p(gram[y])
        grams = bigram + .10 * logits0
        fused = .83 * logits + .55 * bigram
        ranks = [np.argsort(-s, kind="stable")[:3] for s in (logits0, grams, logits, fused)]
        changed += int(not np.array_equal(ranks[1], ranks[3]))
        wins += [vocab.get(target, -1) in top for top in ranks]
    print(lang, "top3/500 freq|gram|neural|fused", wins, "changed", changed, flush=True)


if __name__ == "__main__":
    for license_file in SRC.glob("LICENSE*"):
        shutil.copyfile(license_file, DST / license_file.name)
    emoji()
    for code in ("ru", "en"):
        train_model(code)
    for directory in [SRC, DST]:
        rows = [f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.name}\n"
                for file in sorted(directory.iterdir()) if file.name != "SHA256SUMS"]
        (directory / "SHA256SUMS").write_text("".join(rows), "utf8", newline="\n")

