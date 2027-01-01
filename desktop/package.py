"""Build the native desktop bundle and archive offline after python prepare.py."""

from filecmp import cmp
from importlib.metadata import PackageNotFoundError, distribution, version
from pathlib import Path
import os
import platform
import struct
import subprocess
import sys
import sysconfig
import tarfile
import zipfile

from lad import APP_NAME, EXECUTABLE, __version__

ROOT = Path(__file__).resolve().parent
BUILD = ROOT / "build"
DIST = ROOT / "dist"


def llama_runtime():
    """Optional Windows CPU backend. Never copy a whole engine or model directory."""
    source = os.environ.get("KLAVDIA_LLAMA_DIR")
    if not source or sys.platform != "win32":
        return []
    if platform.machine().lower() not in {"amd64", "x86_64"}:
        raise RuntimeError("This llama.cpp runtime requires Windows x64")
    folder = Path(source).resolve()
    entries = []
    for dest, names in (
        ("llama", (
            "llama-server.exe", "llama-server-impl.dll", "llama-common.dll", "llama.dll",
            "mtmd.dll", "ggml.dll", "ggml-base.dll", "libomp.dll", "ggml-cpu-x64.dll",
            "ggml-cpu-haswell.dll", "ggml-cpu-alderlake.dll", "ggml-cpu-zen4.dll",
        )),
        ("licenses/llama", (
            "BUILD-COMMIT.txt", "LICENSE-llama.cpp", "LICENSE-LLVM-OpenMP", "LICENSE-BoringSSL",
        )),
    ):
        for name in names:
            path = folder / name
            if not path.is_file() or path.is_symlink():
                raise RuntimeError(f"Missing file in KLAVDIA_LLAMA_DIR: {name}")
            entries.append((f"{dest}/{name}", str(path), "DATA"))
    return entries


def license_files():
    """Collect notices from the selected wheels, never the entire environment."""
    data = [(str(ROOT.parent / "LICENSE"), "licenses")]
    for name in ("GPL-3.0-only.txt", "LGPL-3.0-only.txt", "PortAudio.txt"):
        data.append((str(ROOT / "licenses" / name), "licenses"))
    assets = ROOT.parent / "app/src/main/assets"
    for folder, names in (
        ("stream", ("LICENSE", "LICENSE-APACHE-2.0", "NOTICE")),
        ("predict", ("LICENSE-BY-SA-4.0.txt", "LICENSE-CC0.txt", "LICENSE-UNICODE",
                     "NOTICES.txt", "context_AUTHORS.txt", "RU-NOTICE.txt", "NOTICE-EN.txt")),
    ):
        data.extend((str(assets / folder / name), "assets/" + folder) for name in names)

    for folder in (Path(sys.base_prefix), Path(sysconfig.get_path("stdlib"))):
        if (folder / "LICENSE.txt").is_file():
            data.append((str(folder / "LICENSE.txt"), "licenses/Python"))
            break

    qt = version("PySide6-Essentials")
    notes = [
        f"{APP_NAME} {__version__} · Компоненты настольной версии",
        "Исходный код приложения и инструкции по пересборке",
        "https://github.com/aleksgon1/Klava/tree/main/desktop",
        "",
        "Qt, PySide6, Shiboken · © The Qt Company Ltd. and other contributors",
        "The Qt libraries are dynamically linked under LGPL v3. See LGPL-3.0-only.txt",
        "and GPL-3.0-only.txt. You may replace or relink compatible libraries and",
        "reverse engineer the application for debugging modifications to them.",
        f"https://code.qt.io/cgit/qt/qt5.git/tree/?h=v{qt}",
        f"https://code.qt.io/cgit/pyside/pyside-setup.git/tree/?h=v{qt}",
        "https://www.qt.io/licensing/open-source-lgpl-obligations",
        "",
        "Python-SoXR and libsoxr · LGPL v2.1 or later",
        "https://github.com/dofuuz/python-soxr",
        "https://sourceforge.net/projects/soxr/",
        "",
        "Model and dictionary notices are alongside the assets in stream and predict.",
        f"Python {platform.python_version()} · https://github.com/python/cpython",
    ]
    if llama_runtime():
        notes.append("llama.cpp CPU · https://github.com/ggml-org/llama.cpp · licenses/llama")
    names = ["PySide6-Essentials", "shiboken6", "numpy", "onnxruntime", "sounddevice",
             "soxr", "cffi", "pycparser", "packaging", "PyInstaller", "protobuf", "flatbuffers"]
    if sys.platform == "win32":
        names.append("comtypes")
    elif sys.platform == "darwin":
        names += ["pyobjc-core", "pyobjc-framework-Cocoa", "pyobjc-framework-Quartz",
                  "pyobjc-framework-ApplicationServices", "pyobjc-framework-CoreText"]
    for name in names:
        try:
            dist = distribution(name)
        except PackageNotFoundError:
            continue
        notes.append(f"{name} {dist.version} · https://pypi.org/project/{name}/{dist.version}/")
        for file in dist.files or ():
            if file.is_absolute() or ".." in file.parts:
                continue
            if not file.name.lower().startswith(("license", "copying", "notice", "thirdpartynotices")):
                continue
            if file.name.startswith("LicenseRef-Qt-Commercial"):
                continue
            rel = Path(*file.parts[2:]) if ".dist-info/licenses/" in str(file) else Path(file)
            dest = (Path("licenses") / name / rel.parent).as_posix()
            data.append((str(dist.locate_file(file)), dest))
    BUILD.mkdir(exist_ok=True)
    notice = BUILD / "COMPONENTS.txt"
    notice.write_text("\n".join(notes) + "\n", encoding="utf-8")
    data.append((str(notice), "licenses"))
    return data


def make_icon():
    if sys.platform not in {"win32", "darwin"}:
        return
    from PySide6.QtCore import QBuffer, QIODevice
    from PySide6.QtGui import QGuiApplication
    from lad.art import ICON_SIZES, LOGO, render

    app = QGuiApplication([EXECUTABLE, "-platform", "offscreen"])
    BUILD.mkdir(exist_ok=True)
    if sys.platform == "darwin":
        folder = BUILD / f"{EXECUTABLE}.iconset"
        folder.mkdir(exist_ok=True)
        for edge in (16, 32, 128, 256, 512):
            for scale, suffix in ((1, ""), (2, "@2x")):
                path = folder / f"icon_{edge}x{edge}{suffix}.png"
                if not render(LOGO, edge * scale).save(str(path), "PNG"):
                    raise RuntimeError("Cannot render macOS icon")
        subprocess.run(["iconutil", "-c", "icns", "-o", BUILD / f"{EXECUTABLE}.icns", folder], check=True)
    else:
        # The ICO directory points directly to PNG images at each resolution.
        header = bytearray(struct.pack("<HHH", 0, 1, len(ICON_SIZES)))
        payload = bytearray()
        for n in ICON_SIZES:
            buffer = QBuffer()
            buffer.open(QIODevice.WriteOnly)
            if not render(LOGO, n).save(buffer, "PNG"):
                raise RuntimeError("Cannot render Windows icon")
            png = bytes(buffer.data())
            offset = 6 + 16 * len(ICON_SIZES) + len(payload)
            header.extend(struct.pack("<BBBBHHII", n % 256, n % 256, 0, 0, 1, 32, len(png), offset))
            payload.extend(png)
        (BUILD / f"{EXECUTABLE}.ico").write_bytes(header + payload)
    app.quit()


def verify(bundle):
    from lad.assets import MODEL, WORDS

    mac = sys.platform == "darwin"
    files = bundle / ("Contents/Resources" if mac else "_internal")
    for relative, source, _ in llama_runtime():
        if not (files / relative).is_file() or not cmp(files / relative, source, shallow=False):
            raise RuntimeError(f"Missing or changed llama.cpp component: {relative}")
    for folder, names in (("stream", MODEL), ("predict", WORDS)):
        for name in names:
            if not (files / "assets" / folder / name).is_file():
                raise RuntimeError(f"Missing resource {name}")
    if sys.platform in {"win32", "darwin"}:
        suffix = ".dylib" if mac else ".dll"
        if not any(bundle.rglob("libportaudio*" + suffix)):
            raise RuntimeError("Missing native PortAudio library")
    for path in bundle.rglob("*"):
        if path.is_symlink():
            if path.readlink().is_absolute() or not path.resolve(strict=True).is_relative_to(bundle):
                raise RuntimeError(f"External link in bundle: {path.name}")
    if mac:
        subprocess.run(["codesign", "--verify", "--deep", "--strict", bundle], check=True)


def _anonymous(info):
    # Do not put the build machine's user or group name into the release.
    info.uid = info.gid = 0
    info.uname = info.gname = ""
    return info


def package():
    from prepare import prepare

    system = {"win32": "Windows", "darwin": "macOS", "linux": "Linux"}[sys.platform]
    arch = {"amd64": "x64", "x86_64": "x64", "arm64": "arm64",
            "aarch64": "arm64"}[platform.machine().lower()]
    prepare(check=True)
    make_icon()
    subprocess.run(
        [sys.executable, "-m", "PyInstaller", "--noconfirm", f"{EXECUTABLE}.spec"],
        cwd=ROOT, check=True, env={**os.environ, "PYINSTALLER_STRICT_BUNDLE_CODESIGN_ERROR": "1"},
    )
    bundle = DIST / (f"{EXECUTABLE}.app" if system == "macOS" else EXECUTABLE)
    verify(bundle)
    extension = "tar.gz" if system == "Linux" else "zip"
    target = DIST / f"{EXECUTABLE}-{__version__}-{system}-{arch}.{extension}"
    temp = target.with_suffix(".part")
    if system == "macOS":
        # ditto preserves the framework symlinks on which the app signature depends.
        subprocess.run(["ditto", "-c", "-k", "--norsrc", "--noextattr", "--noqtn",
                        "--keepParent", bundle, temp], check=True)
    elif system == "Linux":
        with tarfile.open(temp, "w:gz", compresslevel=5) as archive:
            archive.add(bundle, arcname=bundle.name, filter=_anonymous)
    else:
        with zipfile.ZipFile(temp, "w", zipfile.ZIP_DEFLATED, compresslevel=5) as archive:
            for file in sorted(bundle.rglob("*")):
                if file.is_file():
                    archive.write(file, file.relative_to(DIST))
    temp.replace(target)
    print(target.name, flush=True)


if __name__ == "__main__":
    package()
