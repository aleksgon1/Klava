"""Train the shared RU/EN gesture ranker from locally available word lists.
Run python tools/swipe_train.py from the repository root. Requires NumPy, no network or GPU.
"""

import os
os.environ["OPENBLAS_NUM_THREADS"] = "1"
import math
import struct
from pathlib import Path

import numpy as np

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/predict"
N, BAND, K, HIDDEN = 32, 5, 9, 32
rng = np.random.default_rng(713911)


def layout(ru, split, right, h):
    rows = (["йцукенгшщзхъ", "фывапролджэ", "_ячсмитьбю_"] if ru
            else ["qwertyuiop", "asdfghjkl'", "_zxcvbnm_"])
    xy = {"ё": [0.5, -h]} if ru else {}
    for y, row in enumerate(rows):
        mid = (len(row) + 1) // 2
        spans = [(0, row)] if not split else [(0, row[:mid + 1]), (mid - 1, row[mid - 1:])]
        for start, part in spans:
            width = ((len(rows[0]) + 2) / 2 if split else len(rows[0]))
            unit = width / (len(part) + .3 * part.count("_"))
            for x, key in enumerate(part):
                if key == "_" or (key in xy and not right):
                    continue
                xx = x + .5 + (.3 if part[0] == "_" else 0)
                xy[key] = [unit * xx + (width + 1.8 if start else 0), h * y]
    return xy


def norm(d):
    return np.sqrt((d ** 2).sum(-1))


def resample(x):
    dist = np.zeros(x.shape[:2], dtype=np.float32)
    dist[:, 1:] = norm(np.diff(x, axis=1)).cumsum(1)
    length = dist[:, -1]
    t = length[:, None] * np.linspace(0, 1, N, dtype=np.float32)
    i = (dist[:, None, 1:-1] < t[:, :, None]).sum(2)
    row = np.arange(len(x))[:, None]
    d = dist[row, i]
    f = (t - d) / np.maximum(1e-6, dist[row, i + 1] - d)
    return x[row, i] + (x[row, i + 1] - x[row, i]) * f.clip(0, 1)[:, :, None], length


def stroke(p, sizes):
    # Jitter centres, bias the entire hand, and miss some endpoints.
    speed = rng.random((len(p), 1, 1))
    p = p + rng.normal(size=p.shape) * (.085 + .25 * speed)
    p += rng.normal(size=(len(p), 1, 2)) * (.025 + .14 * speed)
    end = np.arange(len(p)), sizes - 1
    p[end] += rng.normal(size=(len(p), 2)) * .19
    p = p[np.arange(len(p))[:, None], np.minimum(np.arange(p.shape[1]), sizes[:, None] - 1)]
    # Keep repeated letters on one key, with small optional movement.
    # Trim the two incident segments and replace each corner by a rounded bend.
    u, v, w = p[:, :-2], p[:, 1:-1], p[:, 2:]
    trim = rng.uniform(.0, .46, (len(p), v.shape[1], 1)) * (.3 + speed)
    a = v + (u - v) * trim.clip(0, .43)
    b = v + (w - v) * trim.clip(0, .43)
    center = (a + 2 * v + b) / 4
    bend = np.stack([a, center, b], axis=2).reshape(len(p), -1, 2)
    trace = np.concatenate([p[:, :1], bend, p[:, -1:]], 1)
    dense = (trace[:, :-1, None, :] + np.diff(trace, axis=1)[:, :, None, :]
             * np.array([0, .33, .66])[None, None, :, None]).reshape(len(p), -1, 2)
    dense = np.concatenate([dense, p[:, -1:]], 1)
    noise = rng.normal(size=dense.shape) * (.01 + .03 * speed)
    # No jitter on padded points past the end of a word.
    noise[np.arange(dense.shape[1])[None, :] >= (9 * (sizes - 2) + 3)[:, None]] = 0
    return resample((dense + noise).astype(np.float32))


def features(a, b, la, lb, count):
    delta = a - b
    d = norm(delta)
    err = la - lb
    ratio = err / (lb + 1)
    center = delta.mean(1)
    x = [d[:, 0], d[:, -1], d[:, 0] ** 2 + d[:, -1] ** 2,
         np.abs(delta[:, 0, 0]) + np.abs(delta[:, -1, 0]),
         np.abs(delta[:, 0, 1]) + np.abs(delta[:, -1, 1]),
         ratio, np.abs(ratio), np.abs(err), la, lb, count, d.mean(1),
         d.max(1), norm(center), norm(delta - center[:, None, :]).mean(1)]
    # Batched banded DTW and two directed distances.
    aa, bb = a.transpose(1, 2, 0), b.transpose(1, 2, 0)
    left = np.full((N, len(a)), np.inf, dtype=np.float32)
    right = left.copy()
    row = np.full((N + 1, len(a)), np.inf, dtype=np.float32)
    row[0] = 0
    for i in range(N):
        nxt = np.full_like(row, np.inf)
        for j in range(max(0, i - BAND), min(N, i + BAND + 1)):
            cost = (aa[i, 0] - bb[j, 0]) ** 2 + (aa[i, 1] - bb[j, 1]) ** 2
            nxt[j + 1] = cost + np.minimum(row[j], .035 + np.minimum(row[j + 1], nxt[j]))
            np.minimum(left[i], cost, out=left[i])
            np.minimum(right[j], cost, out=right[j])
        row = nxt
    dtw = np.sqrt(row[N] / N)
    x.extend([dtw, np.sqrt(left.mean(0)), np.sqrt(right.mean(0)),
              np.sqrt(left.max(0)), np.sqrt(right.max(0))])
    da, db = a[:, 2:] - a[:, :-2], b[:, 2:] - b[:, :-2]
    angle = 1 - (da * db).sum(-1) / np.maximum(norm(da) * norm(db), 1.e-6)
    x.extend([angle[:, 0], angle[:, -1], angle.mean(1), dtw / (la + 3)])
    return np.stack(x, axis=1).astype(np.float32)


def retrieval(a):
    # A sparse distance proxy with higher endpoint weights mines confusable negatives.
    spans = a[:, [0, 3, 6, 9, 12, 15, 18, 21, 24, 27, 31], :].copy()
    spans[:, [0, -1]] *= 1.6
    return np.ascontiguousarray(spans.reshape(len(a), -1))


def generate(lang, split, right, h, size):
    xy = layout(lang == "ru", split, right, h)
    words = [line.split("\t")[0] for line in (ASSETS / (lang + ".tsv")).read_text("utf8").splitlines()]
    words = [w for w in words if 2 <= len(w) <= 14 and set(w) <= xy.keys() and len(set(w)) > 1][:30000]
    p = np.array([[xy[ch] for ch in w.ljust(14, w[-1])] for w in words], dtype=np.float32)
    count = np.array([len(w) for w in words])
    distinct = 1 + (norm(np.diff(p, axis=1)) > .001).sum(1)
    b, lb = resample(p)
    z = retrieval(b)
    zz = (z * z).sum(1)
    # Draw both frequent/common and less frequent words. The model cannot see labels or frequency.
    labels = (rng.random(size) ** 1.85 * len(p)).astype(int)
    a, la = stroke(p[labels], count[labels])
    q = retrieval(a)
    result = []
    for i in range(0, size, 256):
        idx = slice(i, i + 256)
        dist = zz - 2 * (q[idx] @ z.T)
        dist[np.arange(len(dist)), labels[idx]] = -1.e6
        choices = np.argpartition(dist, K - 1, axis=1)[:, :K].copy()
        rows = np.arange(len(choices))
        first = np.argmin(dist[rows[:, None], choices], 1)
        choices[rows, first] = choices[:, 0]
        choices[:, 0] = labels[idx]
        ix = choices.ravel()
        f = features(a[idx].repeat(K, axis=0), b[ix], la[idx].repeat(K), lb[ix], distinct[ix])
        result.append(f.reshape(-1, K, f.shape[1]))
    print(lang, "split", split, "right", right, "observations", size, flush=True)
    return np.concatenate(result)


def train(data):
    rng.shuffle(data)
    val, data = data[:len(data) // 10], data[len(data) // 10:]
    mean = data.mean(axis=(0, 1), dtype=np.float64).astype(np.float32)
    scale = data.std(axis=(0, 1), dtype=np.float64).astype(np.float32)
    data = ((data - mean) / scale).clip(-6, 6)
    base = val[:, :, 15] + .19 * val[:, :, 2]
    print("Validation, geometry proxy", np.mean(base.argmin(1) == 0), flush=True)
    val = ((val - mean) / scale).clip(-6, 6)
    dim = len(mean)
    params = [(rng.normal(size=(dim, HIDDEN)) * .2).astype(np.float32),
              np.zeros(HIDDEN, dtype=np.float32),
              (rng.normal(size=(HIDDEN, 1)) * .15).astype(np.float32)]
    m = [np.zeros_like(p) for p in params]
    v = [np.zeros_like(p) for p in params]
    w, b, u = params
    t = 0
    for epoch in range(28):
        rng.shuffle(data)
        for i in range(0, len(data), 256):
            a = data[i:i + 256].reshape(-1, dim)
            t += 1
            h = np.maximum(a @ w + b, 0)
            logits = (h @ u).reshape(-1, K)
            dz = np.exp(logits - logits.max(axis=1, keepdims=True))
            dz /= dz.sum(1, keepdims=True)
            dz[:, 0] -= 1
            dz = dz.reshape(-1, 1) / len(logits)
            dh = (dz @ u.T) * (h > 0)
            grads = [a.T @ dh, dh.sum(0), h.T @ dz]
            lr = .006 * (1 - epoch / 32) * math.sqrt(1 - .999 ** t) / (1 - .9 ** t)
            for p, mom, var, g in zip(params, m, v, grads):
                mom *= .9
                mom += .1 * g
                var *= .999
                var += .001 * (g ** 2)
                p -= lr * mom / (np.sqrt(var) + 1e-8)
        if epoch % 4 == 3:
            scores = (np.maximum(val.reshape(-1, dim) @ w + b, 0) @ u).reshape(-1, K)
            z = scores - scores.max(1, keepdims=True)
            print("Validation neural", epoch + 1, np.mean(scores.argmax(1) == 0),
                  "loss", (np.log(np.exp(z).sum(1)) - z[:, 0]).mean(), flush=True)
    with (ASSETS / "swipe.bin").open("wb") as out:
        out.write(struct.pack(">4sii", b"SWN1", dim, HIDDEN))
        for value in [mean, 1 / scale, w.T, b, u]:
            out.write(value.astype(">f4").tobytes())


if __name__ == "__main__":
    train(np.concatenate([generate(lang, split, right, height, 8000)
                          for lang in ["ru", "en"]
                          for split, right, height in [(False, False, 1.35), (False, False, 1.8),
                                                       (True, False, .9), (True, True, 1.18)]]))

