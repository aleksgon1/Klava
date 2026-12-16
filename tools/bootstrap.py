#!/usr/bin/env python3
"""Fetch the pinned build dependencies, or check local copies with --check.

Run python tools/bootstrap.py from the repository checkout. Python 3.9+
and the standard library are sufficient. Nothing is executed or extracted.
"""

import argparse
import hashlib
import re
import sys
import tempfile
import time
from pathlib import Path
from urllib.request import Request, urlopen


ROOT = Path(__file__).resolve().parents[1]
STREAM = Path("app/src/main/assets/stream")
REVISION = "b383b237364db47ff2e0682cde51be5396c97b7b"
GIGA = "https://huggingface.co/ai-babai/gigaam-v4-onnx/resolve/" + REVISION + "/"
ORT = "https://raw.githubusercontent.com/microsoft/onnxruntime/v1.25.1/"
VENDOR = {
    "sherpa-onnx-2.0.3.aar": (
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/"
        "sherpa-onnx-static-link-onnxruntime-2.0.3.aar",
        "7744a3a8f08f017d59c2d8ed8d9b700345561f5abe9f4e06dc6eaef3a0b977b4",
    ),
    "onnxruntime-android-1.25.1.aar": (
        "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/"
        "onnxruntime-android/1.25.1/onnxruntime-android-1.25.1.aar",
        "08ccb60c93bd027843e8227743ddcb0275a00ee706cb0df4bae91cc1a21a55f5",
    ),
    "whisper-v1.7.6.tar.gz": (
        "https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/refs/tags/v1.7.6",
        "166140e9a6d8a36f787a2bd77f8f44dd64874f12dd8359ff7c1f4f9acb86202e",
    ),
    "llama-b5984.tar.gz": (
        "https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/b5984",
        "d89250f36acf11a0072b2ec9a6331a2a06980f81a266d9828556ea15873377c3",
    ),
}


def dependencies():
    """Use the same manifest as the APK. Accept only flat file names."""
    manifest = ROOT / STREAM / "SHA256SUMS"
    entries = {}
    for line in manifest.read_text(encoding="ascii").splitlines():
        match = re.fullmatch(r"([0-9a-f]{64})  ([a-zA-Z0-9][a-zA-Z0-9_.-]*)", line)
        if not match or match[2] in entries:
            raise ValueError("Malformed stream/SHA256SUMS")
        entries[match[2]] = match[1]
    if len(entries) != 15 or sum(name.endswith(".onnx") for name in entries) != 6:
        raise ValueError("Incomplete stream/SHA256SUMS")

    for name, (url, sha) in VENDOR.items():
        yield Path("vendor") / name, url, sha
    for name, sha in entries.items():
        if name.startswith("ort."):
            url = ORT + name[4:]
        elif name in {"LICENSE", "LICENSE-APACHE-2.0", "NOTICE"}:
            url = GIGA + name
        else:
            url = GIGA + "rnnt-streaming-640ms/" + name
        yield STREAM / name, url, sha


def digest(reader, writer=None):
    result = hashlib.sha256()
    while chunk := reader.read(1024 * 1024):
        result.update(chunk)
        if writer is not None:
            writer.write(chunk)
    return result.hexdigest()


def fetch(url, path, expected):
    path.parent.mkdir(parents=True, exist_ok=True)
    for attempt in range(3):
        try:
            request = Request(url, headers={"User-Agent": "Klava-bootstrap/1.0"})
            with tempfile.TemporaryDirectory(dir=path.parent) as folder:
                partial = Path(folder) / "download.part"
                with urlopen(request, timeout=90) as response, partial.open("wb") as file:
                    if not response.geturl().startswith("https://"):
                        raise ValueError("Insecure redirect")
                    if digest(response, file) != expected:
                        raise ValueError("Downloaded file failed SHA-256 verification")
                partial.replace(path)
            return
        except OSError:
            if attempt == 2:
                raise
            time.sleep(2 ** attempt)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true",
                        help="verify all files offline without changing anything")
    args = parser.parse_args()
    missing = False
    for relative, url, expected in dependencies():
        path = ROOT / relative
        if path.is_file():
            with path.open("rb") as file:
                if digest(file) != expected:
                    print(f"SHA-256 mismatch, left unchanged: {relative}", file=sys.stderr)
                    missing = True
                    continue
        elif args.check:
            print(f"Missing: {relative}", file=sys.stderr)
            missing = True
            continue
        else:
            print(f"Fetching {relative}", flush=True)
            fetch(url, path, expected)
        print(f"Verified {relative}")
    return int(missing)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError) as error:
        sys.exit(f"Bootstrap failed: {error}")
