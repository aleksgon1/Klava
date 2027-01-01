# -*- mode: python ; coding: utf-8 -*-
"""Native one-directory build. Run python package.py from this directory."""
import platform
import sys
from pathlib import Path

from PyInstaller.utils.hooks import collect_delvewheel_libs_directory, collect_submodules

sys.path.insert(0, SPECPATH)
from lad import APP_NAME, EXECUTABLE, __version__
from lad.assets import MODEL, PREDICT, STREAM, WORDS
from package import license_files, llama_runtime

root = Path(SPECPATH)
datas = license_files()
for directory, filenames in ((STREAM, MODEL), (PREDICT, WORDS)):
    datas.extend((str(directory / name), "assets/" + directory.name) for name in filenames)

hidden = ["sounddevice", "_sounddevice", "_cffi_backend", "soxr.soxr_ext",
          "onnxruntime.capi.onnxruntime_pybind11_state"]
binaries = []
portaudio = None
win_version = None
if sys.platform == "win32":
    from PyInstaller.utils.win32 import versioninfo as vi

    parts = tuple(map(int, __version__.split("."))) + (0,)
    strings = [
        vi.StringStruct("FileDescription", f"{APP_NAME} · Диктовка"),
        vi.StringStruct("ProductName", APP_NAME),
        vi.StringStruct("ProductVersion", __version__),
        vi.StringStruct("FileVersion", __version__),
        vi.StringStruct("InternalName", EXECUTABLE),
        vi.StringStruct("OriginalFilename", f"{EXECUTABLE}.exe"),
    ]
    win_version = vi.VSVersionInfo(
        ffi=vi.FixedFileInfo(filevers=parts, prodvers=parts),
        kids=[
            vi.StringFileInfo([vi.StringTable("041904B0", strings)]),
            vi.VarFileInfo([vi.VarStruct("Translation", [0x0419, 1200])]),
        ],
    )
    datas, binaries = collect_delvewheel_libs_directory("soxr", datas=datas)
    # Generate UI Automation bindings in memory on the target machine. Never
    # distribute the build user's generated COM wrappers or other type libraries.
    hidden.extend(collect_submodules("comtypes", filter=lambda name: not name.startswith(
        ("comtypes.test", "comtypes.gen.", "comtypes.clear_cache")
    )))
    suffix = "arm64" if platform.machine().lower() == "arm64" else "64bit"
    portaudio = f"libportaudio{suffix}.dll"
elif sys.platform == "darwin":
    for framework in ("objc", "Foundation", "CoreFoundation", "AppKit",
                      "ApplicationServices", "HIServices", "Quartz"):
        hidden.extend(collect_submodules(framework))
    portaudio = "libportaudio.dylib"

if portaudio:
    hidden.append("_sounddevice_data")

a = Analysis(
    [str(root / "main.py")], pathex=[SPECPATH],
    datas=datas, binaries=binaries, hiddenimports=hidden,
    excludes=["tkinter", "comtypes.test", "PySide6.QtQml", "PySide6.QtQuick"],
)
# The sounddevice hook collects libraries for all operating systems, bitnesses
# and ASIO. Only ship the native default backend. Linux uses libportaudio2.
for entries in (a.binaries, a.datas):
    entries[:] = [entry for entry in entries
                  if not Path(entry[0]).name.startswith("libportaudio")
                  or Path(entry[0]).name == portaudio]

pyz = PYZ(a.pure)
exe = EXE(
    pyz, a.scripts, [], exclude_binaries=True, name=EXECUTABLE,
    console=False, upx=False, version=win_version,
    icon=str(root / "build" / f"{EXECUTABLE}.ico") if sys.platform == "win32" else None,
)
# The optional helper has its own DLL directory and runs in a separate process.
# Keep its explicit file list out of dependency analysis for the main executable.
coll = COLLECT(exe, a.binaries, a.datas, llama_runtime(), upx=False, name=EXECUTABLE)

if sys.platform == "darwin":
    # PyInstaller applies an ad-hoc signature when no signing identity is provided.
    app = BUNDLE(
        coll, name=f"{EXECUTABLE}.app", icon=str(root / "build" / f"{EXECUTABLE}.icns"),
        bundle_identifier="ru.lad.dictation", version=__version__,
        info_plist={
            "CFBundleName": APP_NAME,
            "CFBundleDisplayName": APP_NAME,
            "CFBundleShortVersionString": __version__,
            "NSMicrophoneUsageDescription": f"{APP_NAME} использует микрофон для локального распознавания речи.",
            "NSHighResolutionCapable": True,
        },
    )
