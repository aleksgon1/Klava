"""Independent, reversible changes to a preview. Never edit the target here."""
import re
from dataclasses import dataclass
from difflib import SequenceMatcher


_WORD = re.compile(r"[^\W_]+(?:[-’'][^\W_]+)*")
_ASIDE = re.compile(r"^\s*,\s*[^,;.!?…\r\n]{1,64},(?=\s)")


@dataclass(frozen=True)
class Change:
    start: int
    end: int
    replacement: str


def _anchors(left, right):
    a = [m.group().lower() for m in left]
    b = [m.group().lower() for m in right]
    first = 0
    while first < min(len(a), len(b)) and a[first] == b[first]:
        yield first, first
        first += 1
    end_a, end_b = len(a), len(b)
    while end_a > first and end_b > first and a[end_a - 1] == b[end_b - 1]:
        end_a -= 1
        end_b -= 1
    # Limit work on highly repetitive phrases. A very large, unaligned middle
    # stays reversible as one range; layout repairs keep same-index words.
    if (end_a - first) * (end_b - first) <= 1_500_000:
        matcher = SequenceMatcher(None, a[first:end_a], b[first:end_b], autojunk=False)
        for i, j, count in matcher.get_matching_blocks():
            for offset in range(first, first + count):
                yield i + offset, j + offset
    elif end_a == end_b:
        for i in range(first, end_a):
            if a[i] == b[i]:
                yield i, i
    yield from zip(range(end_a, len(a)), range(end_b, len(b)))


def _changes(source, output):
    left, right = list(_WORD.finditer(source)), list(_WORD.finditer(output))
    start = pos = 0

    def gap(end, new_end):
        old, new = source[start:end], output[pos:new_end]
        if old == new:
            return
        # Keep a dropped parenthetical independent of an immediately adjacent
        # change to a time, name or number, including its delimiting commas.
        aside = _ASIDE.match(old)
        if aside and new[:1].isspace() and not _ASIDE.match(new):
            cut = start + aside.end()
            yield Change(start, cut, "")
            if source[cut:end] != new:
                yield Change(cut, end, new)
        else:
            yield Change(start, end, new)

    for i, j in _anchors(left, right):
        x, y = left[i], right[j]
        # Returning a removed sentence opener should also restore lowercase.
        if x.group() == y.group():
            yield from gap(x.start(), y.start())
        else:
            yield from gap(x.end(), y.end())
        start, pos = x.end(), y.end()
    yield from gap(len(source), len(output))


class EditInspection:
    def __init__(self, source, output, *, layout=False):
        self.source = source
        self.reverted = set()
        self._rendered = None
        if layout:
            # Layout correction never changes whitespace. Adjacent switched
            # words should be reversible independently even without anchors.
            words = re.finditer(r"\S+", source)
            self.changes = [Change(m.start(), m.end(), word)
                            for m, word in zip(words, output.split()) if m.group() != word]
            if self.render(0)[0] == output:
                return
            self._rendered = None
        self.changes = list(_changes(source, output))

    def toggle(self, index):
        self.reverted.symmetric_difference_update({index})
        self._rendered = None

    def render(self, selected):
        """Return the exact mixed preview and the active range within it."""
        if self._rendered is None:
            self._rendered = self._compose()
        value, ranges = self._rendered
        start, end = ranges[selected] if 0 <= selected < len(ranges) else (0, 0)
        return value, start, end

    def _compose(self):
        # Navigation only moves the highlight. Rebuild text on a real edit.
        pieces = []
        ranges = []
        offset = cursor = 0
        for i, edit in enumerate(self.changes):
            part = (self.source[edit.start:edit.end] if i in self.reverted else edit.replacement)
            pieces.extend((self.source[cursor:edit.start], part))
            start = edit.start + offset
            ranges.append((start, start + len(part)))
            offset += len(part) - (edit.end - edit.start)
            cursor = edit.end
        pieces.append(self.source[cursor:])
        return "".join(pieces), ranges
