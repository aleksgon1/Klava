"""Bounded, opt-in personal vocabulary. Only entries and aggregates are persisted."""
import json
import math
import re

from .word_file import MAX_WORDS, portable, validate

_WORD = re.compile(r"[А-Яа-яЁёA-Za-z]+(?:['’-][А-Яа-яЁёA-Za-z]+)*")
_PROTECTED = re.compile(r"(?i)(?<!\S)\S*(?:[\\/@#\x60_=<>]|\w\.\w|https?:|\d)\S*")
_MAX_WORDS, _MAX_PAIRS = 384, 96


def _clean(text):
    if not isinstance(text, str) or not 1 <= len(text) <= 68:
        return ""
    if portable(text):
        return text
    parts = text.strip().split()
    if (not 1 <= len(parts) <= 4 or
            any(not _WORD.fullmatch(p) or len(p) > 26 for p in parts)):
        return ""
    return " ".join(parts)


def _simple(text):
    return 2 <= len(text) <= 24 and bool(_WORD.fullmatch(text))


def _mirror_case(source, value):
    if source.isupper() and len(source) > 1:
        return value.upper()
    if source[:1].isupper() and value.islower():
        return value[:1].upper() + value[1:]
    return value


class Personal:
    """Only the UI thread writes. Workers may use the immutable replacement callback."""
    KEY = "personal/v1"

    def __init__(self, settings):
        self.settings = settings
        self.words = {}  # folded spelling -> (display, uses)
        self.rules = {}  # source -> (replacement, 1 = pending, 2 = approved)
        # Approval alone is not provenance. Older installations also have
        # automatically approved case changes, never auto-export those.
        self.manual = set()
        self.offsets = {}
        self.enabled = True
        self.learning = False
        try:
            raw = json.loads(settings.value(self.KEY, "{}", str))
            self.learning = raw.get("learning") is True
            self.enabled = raw.get("enabled") is not False
            for word, n in raw.get("words", [])[-_MAX_WORDS:]:
                if _clean(word) and _simple(word) and isinstance(n, int) and 1 <= n <= 10000:
                    self.words[word.lower()] = (word, n)
            explicit = set(raw.get("manual", [])[:MAX_WORDS])
            for old, new, n in raw.get("rules", [])[-(_MAX_PAIRS + MAX_WORDS):]:
                if _clean(old) and _clean(new) and n in (1, 2):
                    key = old.lower()
                    if key in explicit and n == 2 and key == new.lower() and portable(new):
                        self.manual.add(key)
                    elif len(self.rules) - len(self.manual) >= _MAX_PAIRS:
                        continue
                    self.rules[key] = (new, n)
            for key, x, y, n in raw.get("offsets", [])[-64:]:
                if (len(key) == 1 and _WORD.fullmatch(key) and abs(x) <= .22
                        and abs(y) <= .22 and type(n) is int and 1 <= n <= 32):
                    self.offsets[key] = (x, y, n)
        except (ValueError, AttributeError, TypeError, OverflowError):
            self.words.clear()
            self.rules.clear()
            self.manual.clear()
            self.offsets.clear()
            self.learning = False
        self._compile()

    def _save(self):
        data = {"learning": self.learning, "enabled": self.enabled,
                "words": list(self.words.values()),
                "rules": [(k, *v) for k, v in self.rules.items()],
                "manual": sorted(self.manual),
                "offsets": [(k, *v) for k, v in self.offsets.items()]}
        self.settings.setValue(self.KEY, json.dumps(data, ensure_ascii=False, separators=(",", ":")))

    def _compile(self):
        pairs = {s: v for s, (v, n) in self.rules.items() if self.enabled and n == 2}
        self.prefixes = {s[:i] for s in pairs if s.isalpha() for i in range(1, len(s)+1)}
        if not pairs:
            self._replace = lambda text: text
            return
        # Literal alternatives stay bounded by the correction limit. Thousands
        # of imported spellings are looked up in a map, not compiled into an OR.
        terms = [re.escape(w) for w in sorted(pairs.keys()-self.manual, key=len, reverse=True)]
        if self.manual:
            terms.append(_WORD.pattern)
        pattern = re.compile(r"(?<![\w'’-])(?:" + "|".join(terms) + r")(?![\w'’-])", re.I)

        def replace(text):
            def lookup(m):
                word = m.group()
                return _mirror_case(word, pairs.get(word.lower(), word))

            # Never substitute inside addresses, links, identifiers or codes.
            chunks = []
            cursor = 0
            for guard in _PROTECTED.finditer(text):
                chunks.append(pattern.sub(lookup, text[cursor:guard.start()]))
                chunks.append(guard.group())
                cursor = guard.end()
            chunks.append(pattern.sub(lookup, text[cursor:]))
            return "".join(chunks)
        self._replace = replace

    @property
    def training(self):
        return self.enabled and self.learning

    def configure(self, enabled, learning):
        self.enabled, self.learning = bool(enabled), bool(learning)
        self._compile()
        self._save()

    def apply(self, text):
        return self._replace(text)

    def for_dictation(self):
        """Cache only the latest hypothesis for one microphone session."""
        previous = replace = result = None

        def apply(text):
            nonlocal previous, replace, result
            # Audio arrives every 80 ms; the recognizer advances every 640 ms.
            # _compile publishes a new immutable function on dictionary changes.
            current = self._replace
            if current is not replace or text != previous:
                result = current(text)
                previous, replace = text, current
            return result

        return apply

    def _remember(self, word, weight=1):
        folded = word.lower()
        old, n = self.words.pop(folded, (word, 0))
        if word.islower() or not n or weight > 1:
            old = word
        self.words[folded] = old, min(10000, n + weight)
        if len(self.words) > _MAX_WORDS:
            # Evict low-frequency entries first, preserving the strongest vocabulary.
            del self.words[min(self.words, key=lambda w: self.words[w][1])]

    def learn(self, text):
        if self.training and text.isalpha() and _simple(text):
            self._remember(text)
            self._save()

    def _rule(self, source, target, count, *, manual=False):
        if manual:
            self.manual.add(source)
        else:
            self.manual.discard(source)
        self.rules.pop(source, None)
        self.rules[source] = (target, count)
        if _simple(target) and count == 2:
            self._remember(target, 6)
        self._compile()
        self._save()

    def add(self, source, target):
        """Explicitly supplied spelling or phrase is usable without passive learning."""
        old, new = _clean(source), _clean(target)
        if not old or not new:
            raise ValueError("Введите от одного до четырёх слов без цифр и спецсимволов.")
        key = old.lower()
        manual = key == new.lower() and portable(new)
        if manual and key not in self.manual and len(self.manual) >= MAX_WORDS:
            raise ValueError("В словаре уже 2 048 ручных записей. Удалите ненужные слова.")
        if (not manual and (key not in self.rules or key in self.manual)
                and len(self.rules) - len(self.manual) >= _MAX_PAIRS):
            raise ValueError("В словаре нет места. Удалите ненужную замену.")
        self._rule(key, new, 2, manual=manual)

    def exportable(self):
        return [self.rules[key][0] for key in sorted(self.manual)]

    def import_words(self, words, previous):
        """Apply exactly the selected rows against the previewed snapshot, once."""
        validate(words)
        keys = [word.lower() for word in words]
        if any(key not in previous or self.rules.get(key) != previous[key] for key in keys):
            raise ValueError("Словарь изменился. Повторите импорт.")
        if len(self.manual.union(keys)) > MAX_WORDS:
            raise ValueError("Максимум 2 048 ручных записей. Выберите меньше слов.")
        old_rules, old_manual = self.rules, self.manual
        self.rules, self.manual = old_rules.copy(), old_manual.union(keys)
        for key, word in zip(keys, words):
            self.rules[key] = (word, 2)
        try:
            self._save()
            self.settings.sync()
            if self.settings.status() != self.settings.Status.NoError:
                raise OSError("Не удалось записать словарь.")
        except Exception:
            self.rules, self.manual = old_rules, old_manual
            self._save()
            raise
        self._compile()

    def observe(self, before, after):
        """Learn only a single changed word. No document or context is saved."""
        if not self.training or not before or not after or len(before) + len(after) > 4096:
            return
        if _PROTECTED.search(before) or _PROTECTED.search(after):
            return
        a, b = _WORD.findall(before), _WORD.findall(after)
        if len(a) != len(b):
            return
        changed = [(x, y) for x, y in zip(a, b) if x != y]
        if len(changed) != 1:
            return
        old, new = changed[0]
        if not _simple(old) or not _simple(new):
            return
        key = old.lower()
        previous, n = self.rules.get(key, (None, 0))
        if n == 2 or (not n and len(self.rules) - len(self.manual) >= _MAX_PAIRS):
            return
        self._rule(key, new, 2 if previous == new else 1)

    def words_for_swipe(self):
        result = {}
        if self.enabled:
            for key, (word, n) in self.words.items():
                result[key] = word, min(2.2, .62 * math.log1p(n))
            for value, n in self.rules.values():
                if n == 2 and (_simple(value) or value.lower() in self.manual):
                    key = value.lower()
                    result[key] = value, max(1.6, result.get(key, (None, 0.))[1])
        return result

    def forget(self, source, rule=False):
        entry = (self.rules if rule else self.words).pop(source.lower(), None)
        if rule:
            self.manual.discard(source.lower())
        if rule and entry and entry[1] == 2:
            self.words.pop(entry[0].lower(), None)
        self._compile()
        self._save()

    def clear(self):
        self.words.clear()
        self.rules.clear()
        self.manual.clear()
        self.offsets.clear()
        self._compile()
        self._save()

    def touch(self, key, x, y):
        if not self.training or len(key) != 1 or not key.isalpha() or max(abs(x), abs(y)) > .80:
            return
        a, b, n = self.offsets.get(key, (0., 0., 0))
        n = min(32, n + 1)
        def average(old, new):
            return max(-.22, min(.22, old + (new-old)/n))
        self.offsets[key] = average(a, x), average(b, y), n
        self._save()

    def offset(self, key):
        x, y, n = self.offsets.get(key, (0., 0., 0))
        return (x, y) if self.training and n >= 6 else (0., 0.)
