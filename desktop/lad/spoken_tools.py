"""Optional local formatting for one finished recording. No access to the editor."""
import re

from .concise import spans
from .fillers import _CLI, _CODE, _PROTECTED


# Spellings heard from the recognizer. Match complete terms, never parts of words.
_META = re.compile(r"\b(?:фраза|пример|команда|скажи|цитирую|слов[оаеу]|словами|произнес[иу]|"
                   r"повтори|напиши|букв[аыу]|цитат[ауы]|частиц[ауы]|междомети[ея])\b", re.I)
_TERMS = {
    "гит хаб": "GitHub", "гит лаб": "GitLab", "чат джи пи ти": "ChatGPT",
    "чат gpt": "ChatGPT", "chat gpt": "ChatGPT", "open ai": "OpenAI", "wi fi": "Wi-Fi",
    "опен эй ай": "OpenAI", "вай фай": "Wi-Fi",
    "блю туз": "Bluetooth", "блю тус": "Bluetooth", "ю эс би": "USB",
    "эй пи ай": "API", "ай ти": "IT", "джи пи эс": "GPS", "эйч ди эм ай": "HDMI",
    "гугл плей": "Google Play", "эп стор": "App Store", "ю туб": "YouTube",
    "плей маркет": "Play Маркет", "ай фон": "iPhone", "ай пад": "iPad",
    "мак бук": "MacBook", "мак ос": "macOS", "ай ос": "iOS",
    "виндовс": "Windows", "виндоус": "Windows", "линукс": "Linux",
    "телеграм": "Telegram", "телеграмм": "Telegram", "ват сап": "WhatsApp",
}
_SPELLINGS = {s.replace(" ", ""): term for s, term in _TERMS.items()}
_TERM = re.compile(r"(?<![\w‑-])(?:" + "|".join(
    s.replace(" ", r"[ \t‑-]*") for s in _TERMS) + r")(?![\w‑-])", re.I)
_GAP = re.compile(r"[ \t‑-]+")
# ASR sometimes drops the pause between an edit and «начни новый абзац».
_COMMAND = re.compile(
    r"(?:клавдия[, ]+)?(?:((?:удали|убери) последнее предложение)|"
    r"(?:начни )?новый абзац|замени (?:слово )?([а-яёa-z]{2,32}) на ([а-яёa-z]{2,32}))"
    r"([, ]+начни новый абзац)?[.!]?", re.I)
_DAYS = {"понедельник", "вторник", "среду", "четверг", "пятницу", "субботу", "воскресенье"}
_DAY_PREP = re.compile(r"\bво? $", re.I)
_TOPICS = re.compile(
    r"(?:теперь (?:о|об|про|перейд[её]м)|что касается|по поводу|кстати|другой вопрос|"
    r"следующий (?:пункт|вопрос)|во[- ]вторых|в[- ]третьих|кроме того|подвед[её]м итог[и]?|"
    r"таким образом|в заключение|итак|отдельно (?:о|про)|ещ[её] (?:одно|момент))\b", re.I)
_ITEM_START = re.compile(
    r"(купи(?:те|ть)?|надо купить|нужно купить|список покупок|список дел|в магазин[е]? за|"
    r"список задач|нужно взять|возьми(?:те)?|нам нужно купить|в список покупок)[:,]?\s+"
    r"(.+?)([.!]?)$", re.I)
_SHOPPING = set(("молоко хлеб яйца сыр масло сахар соль муку рис гречку овсянку воду овощи "
                 "лук чеснок картошку картофель помидоры огурцы перец морковь капусту яблоки бананы "
                 "груши апельсины фрукты лимоны зелень курицу мясо рыбу фарш творог сметану кефир "
                 "кофе чай сок сливки йогурт макароны печенье шоколад конфеты колбасу сосиски "
                 "мыло шампунь салфетки бумагу порошок корм батарейки").split())
_CLAUSE = re.compile(r"\b(?:что|чтобы|если|как|но|или|не|потом|пока|когда|а|затем|либо|для|и ещё)\b", re.I)
_ENUM = re.compile(r"(?:^|[,;]\s+|\s+)(первое|второе|третье|четв[её]ртое|пятое)(?:[,.:]| [—–-])?\s+", re.I)


def _initial(text):
    return text[:1].upper() + text[1:]


def _replace(parts, old, new):
    """Only replace an unambiguous whole word in this recording."""
    if old.lower() == new.lower():
        return False
    pattern = re.compile(r"(?<![\w‑-])" + re.escape(old) + r"(?![\w‑-])", re.I)
    hit = None
    for i, (_, sentence) in enumerate(parts):
        for word in pattern.finditer(sentence):
            if hit:
                return False
            hit = i, word
    if not hit:
        return False
    i, word = hit
    gap, sentence = parts[i]
    prefix = sentence[:word.start()]
    if old.lower() in _DAYS and new.lower() in _DAYS:
        prep = "во " if new.lower() == "вторник" else "в "
        prefix = _DAY_PREP.sub(lambda m: _initial(prep) if m[0][0].isupper() else prep, prefix)
    if word[0][0].isupper():
        new = _initial(new)
    parts[i] = (gap, prefix + new + sentence[word.end():])
    return True


def _commands(text):
    parts = []
    cursor = 0
    paragraph = False
    for a, b in spans(text, True):
        gap, sentence = text[cursor:a], text[a:b]
        cursor = b
        command = _COMMAND.fullmatch(sentence)
        if parts and command:
            if command[2]:
                if _replace(parts, command[2], command[3]):
                    paragraph = paragraph or bool(command[4])
                    continue
            else:
                if command[1]:
                    parts.pop()
                paragraph = not command[1] or bool(command[4]) and bool(parts)
                continue
        if paragraph:
            sentence = _initial(sentence)
        parts.append(("\n\n" if paragraph else gap if parts or a == len(gap) else "", sentence))
        paragraph = False
    return "".join(g + s for g, s in parts) + ("\n\n" if paragraph else text[cursor:])


def _as_list(sentence):
    # Only split unpunctuated items if each word is a familiar shopping item.
    intro = _ITEM_START.fullmatch(sentence)
    if intro:
        body = intro[2]
        if _CLAUSE.search(body) or any(c in body for c in "?!:"):
            return sentence
        words = [w for w in body.split() if w.lower() != "и"]
        if all(w.lower() in _SHOPPING for w in words):
            items = words
        else:
            items = re.split(r"\s*(?:;|(?<![0-9]),|,(?![0-9]))\s*|\s+и\s+", body, flags=re.I)
        if 3 <= len(items) <= 20 and all(x.strip() and len(x.split()) <= 4 for x in items):
            return intro[1] + ":\n• " + "\n• ".join(items) + intro[3]
    if sentence.lower().startswith(("первое", "первые — ")):
        # GigaAM can spell the isolated list marker «первое» as «первые».
        # Accept that reading only when the following ordinals are in sequence.
        markers = list(_ENUM.finditer("первое" + sentence[6:]))
        names = [m[1].lower().replace("ё", "е") for m in markers]
        if 3 <= len(names) <= 5 and names == ["первое", "второе", "третье", "четвертое", "пятое"][:len(names)]:
            items = [sentence[m.end():markers[i+1].start() if i+1 < len(names) else None].strip()
                     for i, m in enumerate(markers)]
            if all(items):
                return "\n".join(f"{n}. {item}" for n, item in enumerate(items, 1))
    return sentence


def format_spoken(text: str, commands=False, terms=True, lists=False, paragraphs=False) -> str:
    """Commands are opt-in, standalone sentences. Never parse output as another command."""
    if (not text.strip() or not any((commands, terms, lists, paragraphs))
            or _CLI.search(text) or _CODE.search(text) or _PROTECTED.search(text.lower())
            or _META.search(text.lower().replace("замени слово ", "замени "))):
        return text
    if commands and _COMMAND.search(text):
        text = _commands(text)
    if terms:
        text = _TERM.sub(lambda m: _SPELLINGS.get(_GAP.sub("", m[0].lower()), m[0]), text)
    if not (lists or paragraphs):
        return text
    result = []
    cursor = size = count = 0
    was_list = False
    for a, b in spans(text, True):
        gap, sentence = text[cursor:a], text[a:b]
        cursor = b
        item = _as_list(sentence) if lists else sentence
        is_list = item != sentence
        if "\n" in gap or "\r" in gap:
            size = count = 0
        elif count and (is_list or was_list or (paragraphs and
                (_TOPICS.match(sentence) or size >= 500 or count >= 5 or count >= 3 and size >= 240))):
            gap = "\n\n"
            size = count = 0
        result.extend((gap, item))
        size += len(sentence)
        count += 1
        was_list = is_list
    return "".join(result) + text[cursor:]
