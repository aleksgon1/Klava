"""Small, per-gesture search over words. No text or trajectories are stored."""
from typing import NamedTuple


class Choice(NamedTuple):
    word: str
    score: float
    deviation: float = 0.


def resolve(rows, context, model):
    """Keep distinct plausible prefixes. The next word can settle an earlier tie."""
    if not 1 <= len(rows) <= 12:
        return []
    width, margin = 4, 4.2
    beam = [(0., context[-320:], [])]
    for row in rows:
        if not row:
            return []
        paths = []
        for total, left, words in beam:
            relevance = model.relevance(left) if model and left.strip() else None
            ranked = [(opt.score + (.52 * relevance(opt.word) if relevance else 0.), opt.word)
                      for opt in row]
            ranked.sort(key=lambda item: -item[0])
            for score, word in ranked[:width]:
                if ranked[0][0] - score > margin:
                    break
                choices = [word] + [w for _, w in ranked if w != word][:2]
                paths.append((total + score, (left.rstrip() + " " + word)[-320:], words + [choices]))
        paths.sort(key=lambda item: -item[0])
        beam = [path for path in paths[:width] if paths[0][0] - path[0] <= margin]
    return beam[0][2]
