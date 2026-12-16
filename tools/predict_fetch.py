"""Optional manual refresh of the public CC0 exports. Never run from the app."""
import bz2
import concurrent.futures
import hashlib
import pathlib
import subprocess
import time

DIR = pathlib.Path(__file__).parent / "predict_source"
DIR.mkdir(exist_ok=True)


def request(url, *params):
    return subprocess.check_output(["curl.exe", "-LsSf", "--max-time", "10", "--retry", "2", *params, url])


def corpus(tag, out):
    url = f"https://downloads.tatoeba.org/exports/per_language/{tag}/{tag}_sentences_CC0.tsv.bz2"
    head = request(url, "-I").decode("ascii").lower().splitlines()
    size = int(next(line.split(":")[-1] for line in head if line.startswith("content-length:")))
    chunk = 12 * 1024

    def part(first):
        end = min(size, first + chunk)
        data = request(url, "-r", f"{first}-{end-1}")
        assert len(data) == end - first
        time.sleep(.08)
        return data

    with concurrent.futures.ThreadPoolExecutor(3) as pool:
        packed = b"".join(pool.map(part, range(0, size, chunk)))
    print(url, len(bz2.decompress(packed)), hashlib.sha256(packed).hexdigest(), flush=True)
    (DIR / out).write_bytes(packed)


if __name__ == "__main__":
    corpus("rus", "ru.bz2")
    corpus("eng", "en.bz2")
