"""Sentence boundaries and deletion-only Qwen edits. Keep in sync with Concise.kt."""
import re

from .fillers import _CLI, _CODE, _META, clean_dictation
from .repairs import continuing_restart, find_repairs, render as apply_repairs


_END = re.compile(r"""[.!?…]+[»”"’')\]]*(?=\s|$)""")
_ABBR = re.compile(r"(?i)(?:^|\s)(?:[a-zа-яё]|т\.е|т\.д|ул|стр|им|руб|тыс|млн|см|др|пр|гг|mr|mrs|ms|dr|prof|e\.g|i\.e)\.$")
_QUOTES = re.compile(r"""[«»“”„"]|(?<!\w)['‘]|['’](?!\w)""")
_GUARD = re.compile(r"(?i)[\x60@#_/\\=<>|{}\[\]]|https?:|www\.|[^\W\d_]\.[^\W\d_]")
_WORD = re.compile(r"\w+(?:[-‑’']\w+)*")
_ASIDE = ("собственно говоря", "короче говоря", "так сказать", "как говорится",
          "в общем-то", "это самое", "собственно", "скажем так", "так скажем",
          "как бы это сказать", "как это сказать", "как бы это выразиться",
          "you know", "i mean", "basically")
_SUBJECT = {"я", "мы", "он", "она", "они", "мне", "нам", "i", "we", "he", "she", "they"}
_STUTTER = _SUBJECT | {"в", "на", "по", "для", "из", "про", "к", "хочу", "хотел", "хотела",
                       "the", "a", "to", "for", "in", "on", "my"}
_INTENT = {"хочу", "хотел", "хотела", "хотели", "думаю", "планирую", "собираюсь"}
_RESTART = _INTENT | {"нужно", "надо", "нужен", "нужна", "можем", "хотим", "будем", "буду",
                      "могу", "можно", "мог", "могла", "хотелось", "собираемся", "want", "wanted", "need"}
_RETURN = {"вернуться", "вернусь", "вернёмся", "вернемся", "вернись", "вернулись",
           "вернулся", "вернулась", "возвращаться", "возвращаемся", "возвращаюсь"}
_ASCEND = {"подниматься", "подняться", "поднимаюсь", "поднимаемся", "поднялся", "поднялись",
           "поднялась", "поднимемся", "поднимусь"}
_NEGATIVE = {"не", "нет", "ни", "нельзя", "никогда", "никто", "ничего", "без", "not", "never", "no"}
_CLAUSE = {"а", "но", "что", "чтобы", "как", "если", "когда", "где", "пока", "или", "хотя",
           "почему", "сколько", "потому", "который", "которая", "but", "when", "if", "because"}
_PROMPT = (
    "<|im_start|>system\nСравни два варианта фразы. Сохранился ли смысл после сокращения? "
    "Ответь только ДА или НЕТ. /no_think"
    "<|im_end|>\n<|im_start|>user\nТекст: "
)
_ASSISTANT = "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"


_CONTINUATION = re.compile(r"\s*(?:нет|ой|(?:а\s+)?(?:точнее|вернее)|ошибся|ошиблась|поправка)\b", re.I)
_REPAIR_PROMPT = (
    "<|im_start|>system\nОтветь ДА, только если человек вначале сказал одно, тут же поправился и во втором варианте оставлено уточнение. "
    "Например: «в семь, нет, в восемь» → «в восемь» — ДА. «денег нет, завтра будут» — НЕТ. "
    "Точка перед «нет» или «ой» может обозначать паузу при оговорке. "
    "Ответь только ДА или НЕТ. /no_think"
    "<|im_end|>\n<|im_start|>user\nТекст: "
)


def spans(text: str, final: bool, repairs=False) -> list[tuple[int, int]]:
    """Half-open source ranges. Exclude surrounding whitespace and the unstable tail."""
    found = []
    start = scanned = 0
    quoted = False
    for end in _END.finditer(text):
        if len(_QUOTES.findall(text[scanned:end.end()])) % 2:
            quoted = not quoted
        scanned = end.end()
        if repairs and (_CONTINUATION.match(text, scanned) or continuing_restart(text, start, scanned)):
            continue
        if quoted or (end.group() == "." and _ABBR.search(text[max(start, scanned-16):scanned])):
            continue
        while start < scanned and text[start].isspace():
            start += 1
        if start < end.start():
            found.append((start, scanned))
            start = scanned
    if final:
        stop = len(text.rstrip())
        while start < stop and text[start].isspace():
            start += 1
        if start < stop:
            found.append((start, stop))
    return found


def _choices(words, gaps):
    """Only these spans may be removed, even if the model asks for a rewrite."""
    choices = {}
    n = len(words)
    affirmative = _NEGATIVE.isdisjoint(words)
    for i, word in enumerate(words):
        prev = words[i-1] if i else ""
        after = words[i+1] if i+1 < n else ""
        length = 0
        if word in {"um", "uh", "erm", "uhm", "umm", "uhh", "ээ", "эээ", "эм", "кхм"}:
            length = 1
        elif word == prev and word in _STUTTER:
            length = 1
        elif word in _SUBJECT and after in _RESTART:
            # Keep the first copy. Only accept unpunctuated, literal restarts.
            for size in range(min(5, i, n-i-1), 1, -1):
                chunk = words[i:i+size]
                if (chunk == words[i-size:i] and _NEGATIVE.isdisjoint(chunk)
                        and _CLAUSE.isdisjoint(chunk) and all(w.isalpha() for w in chunk)
                        and all(not g.strip(" \t") for g in gaps[i-size+1:i+size])):
                    length = size
                    break
        elif word == "конечном" and prev == "в" and after == "итоге":
            length = 1
        elif (word == "времени" and affirmative and after in {"я", "ты", "он", "она", "мы", "вы", "они"}
              and i+2 < n and (words[max(0,i-3):i] == ["в", "данный", "момент"]
                               or words[max(0,i-4):i] == ["в", "течение", "всего", "периода"])):
            # «В данный момент времени нет» refers to a lack of time.
            length = 1
        elif (affirmative and (word, after) in {("главная", "суть"), ("главной", "сути"),
                                              ("главную", "суть"), ("главной", "сутью"),
                                              ("совместно", "вместе")} and not gaps[i+1].strip()):
            length = 1
        elif affirmative and word == "обратно" and prev in _RETURN and not gaps[i].strip() and (
                not after or after in {"домой", "в", "на", "к", "за", "из", "сюда", "туда"}):
            length = 1
        elif affirmative and word == "вверх" and prev in _ASCEND and not gaps[i].strip() and (
                not after or after == "по" and i+2 < n and
                words[i+2] in {"лестнице", "ступеням", "ступенькам", "склону", "эскалатору"}):
            length = 1
        elif word == "in" and words[i:i+3] == ["in", "order", "to"]:
            length = 2
        elif word == "ну" and after in _SUBJECT and i+2 < n and words[i+2] not in {"и", "же", "уж"}:
            length = 1
        elif word in {"как", "типа"} and prev in _SUBJECT:
            j = i + (2 if word == "как" else 1)
            if (word == "типа" or after == "бы") and j < n and words[j] in _INTENT:
                length = j-i
        elif not i or "," in gaps[i]:
            for phrase in _ASIDE:
                parts = phrase.split()
                if words[i:i+len(parts)] == parts and "," in gaps[i+len(parts)]:
                    length = len(parts)
                    break
        stop = i + length
        if (length and all(not g.strip(" \t,") for g in gaps[i:stop])
                and not gaps[stop].strip(" \t.!?…" if stop == n else " \t,")):
            choices[i] = length
    return choices


def _select(words, choices, reply):
    # Accept a cleaned sentence only when it is an exact subsequence with allowed gaps.
    proposed = _WORD.findall(reply.lower())
    if not proposed:
        return set()
    skip = set()
    i = j = 0
    while i < len(words):
        if j < len(proposed) and words[i] == proposed[j]:
            i += 1
            j += 1
        elif i in choices:
            skip.update(range(i, i + choices[i]))
            i += choices[i]
        else:
            break
    if i == len(words) and j == len(proposed):
        return skip
    # The model sometimes names deletion spans. Do not apply ambiguous matches.
    skip.clear()
    for line in re.split(r"[\r\n,;]+", reply.lower()):
        parts = _WORD.findall(line)
        if not parts:
            continue
        matches = [i for i, count in choices.items() if words[i:i+count] == parts]
        if len(matches) != 1:
            return set()
        i = matches[0]
        skip.update(range(i, i+choices[i]))
    return skip


def revise(text: str, generate, approved=None) -> str:
    """Return words reconstructed only from this input. Never insert generated text."""
    if (_QUOTES.search(text) or _GUARD.search(text) or _META.search(text.lower())
            or _CLI.search(text) or _CODE.search(text)):
        return text
    base = clean_dictation(text) or text
    if not base.strip() or len(text.encode("utf-16-le")) > 1600:
        return base
    tokens, gaps = [], []
    end = 0
    for m in _WORD.finditer(base):
        gaps.append(base[end:m.start()])
        tokens.append(m.group())
        end = m.end()
    gaps.append(base[end:])
    words = [w.lower() for w in tokens]
    choices = _choices(words, gaps)
    skip = {j for i, count in choices.items() for j in range(i, i+count)}
    candidate = _render(base, words, tokens, gaps, skip)
    # Both shortening and repairs are judged by the very same inference. Keep the
    # alternatives in source coordinates for independent undo in the editor.
    changes = find_repairs(candidate) if approved is not None and find_repairs(text) else []
    if changes:
        proposed = apply_repairs(candidate, changes, set())
        try:
            reply = generate(_REPAIR_PROMPT + text + "\nКороче: " + proposed + _ASSISTANT, 6)
        except Exception:
            return base
        if reply.strip().lower().rstrip(".!") in ("да", "yes"):
            approved.extend(changes)
            return candidate
        return text
    if candidate == text:
        return text
    try:
        reply = generate(_PROMPT + text + "\nКороче: " + candidate + _ASSISTANT, 6).strip()
    except Exception:
        return base
    if not reply or len(reply) > 1024:
        return base
    decision = reply.lower().rstrip(".!")
    if decision in ("да", "yes"):
        return candidate
    if decision in ("нет", "no"):
        return text
    return _render(base, words, tokens, gaps, _select(words, choices, reply))


def _render(base, words, tokens, gaps, skip):
    if not skip or len(words)-len(skip) < 2:
        return base
    # Do not treat an acronym or a title-cased name inside a sentence as a filler.
    if any(tokens[i] != words[i] and not (i == 0 and tokens[i][1:] == words[i][1:]
                                         or tokens[i] == "I") for i in skip):
        return base
    result = [gaps[0]]
    prev = -1
    for i, token in enumerate(tokens):
        if i in skip:
            continue
        if prev < 0:
            if i and tokens[0][0].isupper():
                token = token[0].upper() + token[1:]
        elif i == prev + 1:
            result.append(gaps[i])
        else:
            comma = words[i] in _CLAUSE and any("," in g for g in gaps[prev+1:i+1])
            result.append(", " if comma else " ")
        result.append(token)
        prev = i
    return "".join(result) + gaps[-1]
