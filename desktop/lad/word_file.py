"""The portable dictionary contains only single, user-approved spellings.

Keep the wire format and fixture in sync with WordFile.kt. No settings dump,
typing history, correction sources, weights, profile names or touch offsets.
"""
import re

MAGIC = "Klavdia-words-v1"
MAX_WORDS = 2048
MAX_BYTES = 256 * 1024
_WORD = re.compile(r"[А-Яа-яЁё]+(?:[-’'][А-Яа-яЁё]+)*|[a-zA-Z]+(?:[-’'][a-zA-Z]+)*")


def portable(word):
    return isinstance(word, str) and 1 <= len(word) <= 48 and bool(_WORD.fullmatch(word))


def validate(words):
    if (not 1 <= len(words) <= MAX_WORDS or not all(map(portable, words))
            or len({w.lower() for w in words}) != len(words)):
        raise ValueError("Допускается до 2 048 разных слов на русском или английском.")


def encode_words(words):
    validate(words)
    return (f"{MAGIC}\t{len(words)}\n" + "\n".join(words) + "\n").encode("utf-8")


def decode_words(data):
    if len(data) > MAX_BYTES:
        raise ValueError("Файл больше 256 КБ.")
    lines = data.decode("utf-8-sig").replace("\r\n", "\n").removesuffix("\n").split("\n")
    header, words = lines[0], lines[1:]
    if header != f"{MAGIC}\t{len(words)}":
        raise ValueError("Выберите целый файл словаря Клавдии.")
    validate(words)
    return words
