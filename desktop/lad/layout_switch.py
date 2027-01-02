"""Conservative, local corrections for text typed on the wrong keyboard."""
from functools import lru_cache
import re

from .assets import PREDICT

BRANDS = {s.lower(): s for s in (
    "GitHub", "Telegram", "YouTube", "WhatsApp", "Android", "Windows", "Linux",
    "Клавдия", "GigaAM", "ChatGPT", "Google", "OpenAI", "Python", "Qwen", "iPhone",
)}
_EN = chr(96) + "qwertyuiop[]asdfghjkl;'zxcvbnm,." + '~QWERTYUIOP{}ASDFGHJKL:"ZXCVBNM<>'
_RU = "ёйцукенгшщзхъфывапролджэячсмитьбю"
_RU += _RU.upper()
_MAP = str.maketrans(_EN + _RU, _RU + _EN)


def alternate(word: str) -> str:
    return word.translate(_MAP)


@lru_cache(maxsize=1)
def _vocabulary():
    words = set(BRANDS)
    for name in ("en.tsv", "ru.tsv", "en.extra.tsv", "ru.extra.tsv"):
        with (PREDICT / name).open(encoding="utf-8") as entries:
            words.update(line.partition("\t")[0] for line in entries)
    return words


def fix_layout(text: str) -> str:
    # Inspect one whitespace-delimited token at a time. Never split identifiers,
    # links, paths, addresses, mixed scripts or alphanumeric product codes.
    known = _vocabulary()

    def fix(match):
        token = match.group()
        if not 3 <= len(token) <= 50:
            return token
        raw = token.lstrip("«“(\u201e")
        core = raw.rstrip("»”).,;:!?…")
        if len(core) < 3 or core.lower() in known:
            return token
        for part in (core, raw):
            if not re.fullmatch(r"[A-Za-z\[\];',.]+|[А-Яа-яёЁ]+", part):
                continue
            variant = alternate(part)
            key = variant.lower()
            if key in known:
                name = BRANDS.get(key, variant)
                return token[:len(token)-len(raw)] + name + raw[len(part):]
        return token

    return re.sub(r"\S+", fix, text)
