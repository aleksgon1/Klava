"""Download the desktop weights with the repository's pinned manifest."""
import argparse
import sys
from pathlib import Path

from lad.assets import MODEL, PREDICT, STREAM, WORDS

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
from bootstrap import dependencies, digest, fetch


def prepare(check=False):
    urls = {p.name: url for p, url, _ in dependencies()}
    for folder, files in ((STREAM, MODEL), (PREDICT, WORDS)):
        hashes = {line.split()[1]: line.split()[0] for line in
                  (folder / "SHA256SUMS").read_text(encoding="utf-8").splitlines()}
        for filename in files:
            file = folder / filename
            expected = hashes[filename]
            if not file.exists() and not check and filename.endswith(".onnx"):
                print("Fetching", filename, flush=True)
                fetch(urls[filename], file, expected)
            with file.open("rb") as reader:
                if digest(reader) != expected:
                    raise ValueError(f"SHA-256 mismatch: {filename}")
            print("OK", filename)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="offline verification only")
    prepare(parser.parse_args().check)
