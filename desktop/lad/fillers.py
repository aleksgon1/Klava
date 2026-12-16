"""Conservative Russian dictation cleanup. Keep in sync with Android Fillers.kt."""
import re
from unicodedata import category


_RUSSIAN = re.compile(r"[А-яЁё]")
_LOWER = re.compile(r"[а-яё]+")
_BOUNDARY = re.compile(r"((?<![.!?…])[.!?…]+(?=\s|$)|[\r\n]+)")
_WORD = re.compile(r"\w+(?:[-‑’']\w+)*")
_PAUSE = re.compile(r"э(?:[-‑]?э)+|э+(?:[-‑]?м)+|м(?:[-‑]?м){2,}")
_PROTECTED = re.compile(r"""[«»“”„"'‘’\x60@#_/\\=<>|{}\[\]]|https?:|www\.|[^\W_]\.[^\W\d_]""")
_META = re.compile(
    r"(?:^|\s)(?:слов[оаеу]|словами|произнес[иу]|повтори|напиши|букв[аыу]|"
    r"цитат[ауы]|частиц[ауы]|междомети[ея])(?:\s|,|$)"
)

# Technical.looksLikeCode in TextRules.kt protects the entire utterance.
_CLI = re.compile(
    r"(?:^|[\s;|>])(?:git|adb|curl|wget|sudo|npm|npx|pip3?|python3?|ssh|scp|rsync|"
    r"gradlew?|docker|bash|cmd|pwsh|powershell|kubectl|apt|chmod|chown|mkdir|rmdir|"
    r"rm|mv|cp|echo|ping|ls|cd|del|dir|node|yarn|pnpm|cargo|systemctl|netsh|"
    r"ipconfig|tracert|brew|dnf|winget|javac|sh)(?:\.exe)?[ \t]+\S", re.I | re.M
)
_CODE = re.compile(
    r"\x60|<[/!?]?[a-z][^>\n]*>|=>|->|::|!=|==|:=|&&|\|\||\+\+|[{}]|"
    r"(?<![a-z_])[a-z_]\w*\([^)]*\)|(?:^|\s)[^\W\d]\w*\s*=[^=]|"
    r"(?:^|\s)--[a-z]|^\s*[/#!][^\W\d]|^\s*[$>]\s|"
    r"^\s*(?:fun|def|const|var|val|import|package|SELECT|UPDATE|INSERT|DELETE|ALTER|DROP)\s+[\w*]+",
    re.I | re.M
)

_OPENINGS = {"я", "мы", "мне", "нам", "сегодня", "завтра", "вчера", "сейчас",
             "хочу", "хотел", "хотела", "давайте"}
_HESITANT = {"я", "мы", "мне", "нам", "он", "она", "они"}
_EMPHASIS = {"и", "а", "же", "уж", "да", "нет", "что", "как", "зачем", "почему",
             "ладно", "вот", "тогда"}
_CLAUSE = {"что", "но", "а", "или", "когда", "где", "если", "чтобы", "потому",
           "который", "которая", "как", "почему", "сколько", "зачем", "пока", "хотя"}
_INTENT = {"хочу", "хотел", "хотела", "хотели", "думаю", "думаем", "планирую", "собираюсь"}


def clean_dictation(text: str) -> str:
    """Process only completed speech. Preserve punctuation and line breaks."""
    if (not _RUSSIAN.search(text) or _PROTECTED.search(text.lower())
            or _CLI.search(text) or _CODE.search(text)):
        return text
    parts = _BOUNDARY.split(text)
    for i in range(0, len(parts), 2):
        parts[i] = _sentence(parts[i])
    return "".join(parts)


def _sentence(text: str) -> str:
    if _META.search(text.lower()):
        return text
    # Python's \w omits combining marks. Include them in the spans and
    # recover spelling from the unmodified text, including stress marks.
    spans = "".join("_" if category(c).startswith("M") else c for c in text)
    tokens, gaps = [], []
    end = 0
    for match in _WORD.finditer(spans):
        gaps.append(text[end:match.start()])
        end = match.end()
        tokens.append(text[match.start():end])
    gaps.append(text[end:])
    if len(tokens) < 2:
        return text

    words = [token.lower() for token in tokens]
    simple = [not gap.strip(" \t,") for gap in gaps]
    comma = ["," in gap for gap in gaps]
    skip = [False] * len(words)
    first = 0
    for i, a in enumerate(words):
        while first < i and skip[first]:
            first += 1
        if skip[i] or not simple[i] or not simple[i + 1]:
            continue
        prev = words[i - 1] if i else ""
        if _PAUSE.fullmatch(a):
            skip[i] = ((a[0] != "м" or len(words) > 2 and not prev[-1:].isdecimal())
                       and not all(ch.isupper() for ch in tokens[i]))
            continue
        if i + 1 == len(words):
            continue
        b = words[i + 1]
        c = words[i + 2] if i + 2 < len(words) else ""
        d = words[i + 3] if i + 3 < len(words) else ""
        initial = first == i
        aside = not initial and comma[i] and comma[i + 1]
        lead = initial and comma[i + 1] and b not in _EMPHASIS and bool(c)
        if a in ("я", "мы"):
            skip[i] = initial and (b == a and c in _INTENT and not comma[i + 2]
                                   or _PAUSE.fullmatch(b) and c == a and simple[i + 2] and d in _INTENT)
        elif a == "ну":
            before_intent = b == "вот" and c in _HESITANT and d in _INTENT and simple[i + 2]
            before_intro = b == "в" and c == "общем" and d in _OPENINGS and comma[i + 3]
            before_pause = _PAUSE.fullmatch(b) and c in _OPENINGS and d and simple[i + 2]
            statement = (b in _OPENINGS and c and
                         (comma[i + 1] or c not in _EMPHASIS or c == "вот" and d in _INTENT))
            skip[i] = (aside and b not in _EMPHASIS and b != "не"
                       or initial and (statement or before_intent or before_intro or before_pause
                                       or comma[i + 1] and b == "короче" and comma[i + 2]))
            if initial and before_intent:
                skip[i + 1] = True
        elif a == "короче":
            skip[i] = b != "чем" and (lead or aside or initial and b in _HESITANT and c in _INTENT)
        elif a == "значит":
            skip[i] = aside and prev in _HESITANT and b not in _CLAUSE and b != "не"
        elif a == "типа":
            skip[i] = aside and prev in _HESITANT and b != "не"
        elif a == "вот":
            skip[i] = (prev in _HESITANT and not comma[i]
                       and (b in _INTENT or b == "короче" and comma[i + 1] and comma[i + 2]))
        elif a in ("как", "в"):
            filler = (a == "как" and b == "бы" and prev in _HESITANT
                      or a == "в" and b == "общем" and (initial or prev in _HESITANT))
            if (filler and not comma[i + 1] and simple[i + 2] and comma[i + 2]
                    and (initial or comma[i]) and c and c != "не" and c not in _CLAUSE):
                skip[i] = skip[i + 1] = True

    kept = [i for i, drop in enumerate(skip) if not drop]
    if len(kept) == len(words) or not any(
            _LOWER.search(words[i]) and not _PAUSE.fullmatch(words[i]) for i in kept):
        return text

    result = [gaps[0]]
    last = -1
    for i in kept:
        spelling = tokens[i]
        if last >= 0:
            if i == last + 1:
                result.append(gaps[i])
            elif words[i] in _CLAUSE and any(comma[last + 1:i + 1]):
                result.append(", ")
            else:
                result.append(" ")
        elif i > 0 and tokens[0][0].isupper() and _LOWER.fullmatch(spelling):
            spelling = spelling[0].upper() + spelling[1:]
        result.append(spelling)
        last = i
    result.append(gaps[-1])
    return "".join(result)
