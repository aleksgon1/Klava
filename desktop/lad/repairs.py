"""Explicit Russian spoken corrections. Keep rules and fixtures in sync with Repairs.kt."""
from dataclasses import dataclass
import re

from .fillers import _CLI, _CODE, _META


@dataclass(frozen=True)
class Repair:
    start: int
    end: int  # exclusive, in the original transcript
    before: str
    after: str


_MARK = re.compile(r"(?<!\w)(?:ой[, \t]+нет|а[ \t]+(?:точнее|вернее)|нет|ой|точнее|вернее|"
                   r"ошибся|ошиблась|поправка)(?!\w)", re.I)
_GUARD = re.compile(r"""[«»“”„"'‘’\x60@#_/\\=<>|{}\[\]+]|https?:|www\.|[^\W\d_]\.[^\W\d_]|"""
                    r"\b(?:телефон\w*|номер\w*|сч[её]т\w*|реквизит\w*|карт[аыуе]|код\w*|"
                    r"парол\w*|паспорт\w*|инн|бик|снилс|пин|команд\w*|фраз\w*)\b", re.I)
_NEG = re.compile(r"\b(?:не|ни|если|либо|или|иначе|кроме|без|нельзя|нет|разве|вряд|может|"
                  r"допустим|например|вместо|ли|только)\b", re.I)
_TAIL = re.compile(r"[ \t,–—-]*(?:(?:уже|зато|ещё|еще|точно|вроде)[ \t]+)?"
                   r"(?:да|нет|есть|будет|будут|было|были|буду|тоже|также|не|ни|либо|или|"
                   r"если|тогда|ли|может|раз[ауы]?|человек\w*|рубл\w*)\b", re.I)
_BEFORE = " \t,.…–—-"
_AFTER = " \t,:–—-"
_PREP = r"(?P<prep>в|во|на)[ \t]+"
_DAYS = r"(?:понедельник|вторник|среду|четверг|пятницу|субботу|воскресенье)"
_REL = r"(?:сегодня|завтра|послезавтра|вчера|позавчера)"
_MONTHS = "января февраля марта апреля мая июня июля августа сентября октября ноября декабря".split()
_HOURS = "ноль час два три четыре пять шесть семь восемь девять десять одиннадцать двенадцать".split()
_CLOCK = (r"(?P<h>[01]?[0-9]|2[0-3]|один|" + "|".join(_HOURS) + r")"
          r"(?::(?P<min>[0-5][0-9])|(?:[ \t]+час(?:а|ов)?)?"
          r"(?:[ \t]+(?P<period>утра|дня|вечера|ночи))?)")
_DATE = (r"(?P<day>0?[1-9]|[12][0-9]|3[01])(?:\.(?P<mo>0[1-9]|1[0-2])"
         r"(?:\.(?P<year>(?:19|20)[0-9]{2}))?|[ \t]+(?P<month>" + "|".join(_MONTHS) + r"))")
_UNIT = (r"(?P<n>[1-9][0-9]{0,5})[ \t]+(?P<unit>тысяч(?:и|а)?(?:[ \t]+рублей)?|"
         r"рублей|рубля|рубль|евро|долларов|кг|граммов|метров|км|литров|минут|дней|штук)")
_COLOR = (r"(?:красн|син|зел[её]н|бел|ч[её]рн|голуб|ж[её]лт|оранжев|розов|сер|фиолетов|"
          r"коричнев|бежев|бирюзов|бордов|золот|серебрист)(?P<ending>ый|ий|ой|ая|яя|ое|ее|ые|ие|"
          r"ую|юю|ого|его|ому|ему|ым|им|ых|их|ом|ем|ыми|ими|ей)")
_SOFT = dict(zip("ий яя ее ие юю его ему им их ем ими ей".split(),
                 "ый ая ое ые ую ого ому ым ых ом ыми ой".split()))
_NAME = r"[а-яё]{3,25}"
_RECIPIENT = re.compile(
    r"\b(?:отправь|отправить|отправлю|отправим|перешли|передай|скинь|пришли|покажи|"
    r"позвони|позвоню|позвонить|скажи|ответь|сообщи|подари|пригласи|зови|позови|"
    r"встреть|вызови|предупреди|для|с|к)[ \t]+$", re.I)
_FAMILIAR = set(("саше маше лене кате диме коле оле ане ване пете мише наташе свете юле никите "
                 "андрею алексею александру сергею дмитрию максиму ивану петру елене анне марии "
                 "ирине ольге маме папе брату сестре другу подруге").split())
_RESTART = (
    r"(?:(?:хотя|ой|стоп)[, \t]+)?(?:нет[, \t]+)?(?:давай(?:те)? по[- ]другому|"
    r"переформулирую|скажу иначе|лучше так|начну заново|давай(?:те)? сначала)")
_LEAD = (r"(?:я )?(?:хотел[аи]?|хочу|собирался|собиралась|хотелось бы) "
         r"(?:(?:тебе|вам|у тебя|у вас) )?(?:сказать|спросить|уточнить|предложить|написать)"
         r"(?: (?:тебе|вам|у тебя|у вас))?(?:,? (?:что|как|когда|почему|может))?")
_REFRAME = re.compile(_LEAD + r"[,.…–— \t]+" + _RESTART +
                      r"[,.:…–— \t]+([а-яё][^.!?…\n\r]{3,180}[.?!…]*)", re.I)
_AGAIN = re.compile(r"[ \t]*" + _RESTART + r"\b", re.I)
_AFTER_AGAIN = re.compile(_LEAD + r"[,.…–— \t]+" + _RESTART + r"[. …]+$", re.I)


def continuing_restart(text, start, stop):
    """ASR can put a stop before or after a mid-sentence restart."""
    return (_AGAIN.match(text, stop) or
            (stop - start < 160 and _AFTER_AGAIN.fullmatch(text[start:stop].lstrip())))


_PATTERNS = [
    ("day", _PREP + _DAYS), ("relative", _REL),
    ("date", "(?:" + _PREP + ")?" + _DATE),
    ("time", _PREP + _CLOCK), ("amount", _UNIT), ("color", _COLOR), ("recipient", _NAME)
]
_RULES = [(kind, re.compile(r"(?<![\w.:,+-])" + rule + r"\Z", re.I),
           re.compile(rule + r"(?![\w:-]|[.,][0-9])", re.I))
          for kind, rule in _PATTERNS]
_SCHEDULE = re.compile(r"\b(?:встреч\w*|встретимся|нач[ан]\w*|приду|приеду|созвон\w*|"
                       r"позвон\w*|завтра|сегодня|собрани\w*|будильник)\b", re.I)
_SENTENCE = re.compile(r"[.!?…;\r\n]")


def _date_ok(match):
    month = int(match["mo"]) if match["mo"] else _MONTHS.index(match["month"].lower()) + 1
    year = int(match["year"] or 2000)
    leap = year % 4 == 0 and (year % 100 != 0 or year % 400 == 0)
    return int(match["day"]) <= (31, 29 if leap else 28, 31, 30, 31, 30,
                                 31, 31, 30, 31, 30, 31)[month-1]


def _hour(match, period):
    word = match["h"].lower()
    hour = int(word) if word.isdigit() else (1 if word == "один" else _HOURS.index(word))
    if not 1 <= hour <= 12:
        return None
    if period in ("дня", "вечера"):
        hour = hour % 12 + 12
    elif period == "ночи":
        hour %= 12
    elif hour == 12:
        return None
    return f'{match["prep"]} {hour:02d}:00'


def _pair(kind, old, new, context, tail):
    left, right = old[0], new[0]
    if kind == "recipient":
        if not _RECIPIENT.search(context) or left.lower() == right.lower():
            return None
        names = all(w.istitle() or w.lower() in _FAMILIAR for w in (left, right))
        return (left, right) if names else None
    if kind == "color":
        def form(m):
            ending = m["ending"].lower()
            if ending == "ой" and m[0].lower().startswith(("голуб", "золот")):
                return "ый"
            return _SOFT.get(ending, ending)
        if form(old) != form(new):
            return None
    if kind in ("day", "time", "date"):
        a, b = [(m["prep"] or "").lower().replace("во", "в") for m in (old, new)]
        if a != b:
            return None
    if kind == "date":
        if (not _date_ok(old) or not _date_ok(new) or bool(old["mo"]) != bool(new["mo"])
                or bool(old["year"]) != bool(new["year"])):
            return None
    if kind == "amount":
        # Never combine different scales or swallow only the last group of a large number.
        if (old["unit"].lower() != new["unit"].lower() or re.search(r"[0-9+\-−]\s*$", context)
                or re.match(r"\s+(?:руб\w*|доллар\w*|евро|[0-9])", tail, re.I)):
            return None
    if kind == "time":
        if bool(old["min"]) != bool(new["min"]):
            return None
        if new["min"]:
            if not old["h"].isdigit() or not new["h"].isdigit():
                return None
        elif new["period"]:
            left = _hour(old, (old["period"] or new["period"]).lower())
            right = _hour(new, new["period"].lower())
            if not left or not right:
                return None
        elif (old["period"] or not ("час" in right.lower() or _SCHEDULE.search(context))
              or re.match(r"[ \t]+\w", tail)):
            return None
    if left.lower() == right.lower():
        return None
    first = right[0].upper() if left[0].isupper() else right[0].lower()
    return left, first + right[1:]


def find_repairs(text: str) -> list[Repair]:
    """Match a pair of comparable values, never delete arbitrary words before «нет»."""
    if _GUARD.search(text) or _META.search(text.lower()):
        return []
    if _CLI.search(text) or _CODE.search(text):
        return []
    # Only an abandoned introductory clause is expendable; keep the entire
    # explicit replacement and allow the user to restore the original verbatim.
    restart = _REFRAME.fullmatch(text)
    if restart and len(restart[1].split()) >= 2:
        return [Repair(0, len(text), text, restart[1][0].upper() + restart[1][1:])]
    if not _MARK.search(text):
        return []
    result = []
    # Bound both searches per marker, including on long unpunctuated dictation.
    for cue in _MARK.finditer(text):
        start = max(0, cue.start() - 96)
        left = text[start:cue.start()].rstrip(_BEFORE)
        chunk = text[cue.end():cue.end() + 96]
        right = chunk.lstrip(_AFTER)
        if not left or not right or start + len(left) == cue.start() or right == chunk:
            continue
        # «В среду нет, в пятницу свободен» is often an absence, not a correction.
        if (cue[0].lower() == "нет" and not text[start + len(left):cue.start()].strip()
                and chunk[:len(chunk)-len(right)].strip()):
            continue
        for kind, before, after in _RULES:
            old = before.search(left)
            if not old:
                continue
            new = after.match(right)
            if not new:
                break
            a = start + old.start()
            b = cue.end() + len(chunk) - len(right) + new.end()
            stop = result[-1].end if result else 0
            context = _SENTENCE.split(text[max(stop, a-180):a])[-1]
            tail = text[b:b+96]
            if (a < stop or _NEG.search(context) or _TAIL.match(tail)
                    or _MARK.match(tail.lstrip(_BEFORE)) or _MARK.search(context)):
                break
            pair = _pair(kind, old, new, context, tail)
            if pair:
                result.append(Repair(a, b, *pair))
            break
    return result


def render(text: str, repairs: list[Repair], reverted: set[int]) -> str:
    """Always rebuild from the same transcript, so toggles cannot shift later offsets."""
    pieces = []
    cursor = 0
    for index, change in enumerate(repairs):
        pieces.append(text[cursor:change.start])
        pieces.append(change.before if index in reverted else change.after)
        cursor = change.end
    pieces.append(text[cursor:])
    return "".join(pieces)
