"""Reusable offline Qwen process. No shell, proxy, transcript or chat history."""
import ctypes
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
from threading import Event
from time import monotonic


MODEL_NAME = "Qwen3-1.7B-Q4_K_M.gguf"
MODEL_SIZE = 1107409472
MODEL_SHA256 = "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897"
_HOST = "127.0.0.1"
_EXE = "llama-server.exe"
_ERRORS = (OSError, ValueError, http.client.HTTPException, subprocess.SubprocessError)


def runtime_dir() -> Path | None:
    if sys.platform != "win32":
        return None
    if getattr(sys, "frozen", False):
        directory = Path(sys._MEIPASS) / "llama"
    elif os.environ.get("KLAVDIA_LLAMA_DIR"):
        directory = Path(os.environ["KLAVDIA_LLAMA_DIR"]).resolve()
    else:
        return None
    return directory if (directory / _EXE).is_file() else None


def _own_process(process):
    """Windows closes this handle on process exit, even if the UI crashes."""
    from ctypes import wintypes as w

    class ExtendedLimits(ctypes.Structure):
        _fields_ = [
            ("time_limits", ctypes.c_longlong * 2), ("flags", w.DWORD),
            ("working_sets", ctypes.c_size_t * 2), ("process_limit", w.DWORD),
            ("affinity", ctypes.c_size_t), ("priority", w.DWORD), ("scheduling", w.DWORD),
            ("io_counters", ctypes.c_ulonglong * 6), ("memory_limits", ctypes.c_size_t * 4),
        ]

    api = ctypes.WinDLL("kernel32", use_last_error=True)
    api.CreateJobObjectW.restype = w.HANDLE
    api.SetInformationJobObject.argtypes = (w.HANDLE, ctypes.c_int, w.LPVOID, w.DWORD)
    api.AssignProcessToJobObject.argtypes = (w.HANDLE, w.HANDLE)
    api.CloseHandle.argtypes = (w.HANDLE,)
    job = api.CreateJobObjectW(None, None)
    if not job:
        raise ctypes.WinError(ctypes.get_last_error())
    limits = ExtendedLimits()
    limits.flags = 0x2000  # JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
    if not (api.SetInformationJobObject(job, 9, ctypes.byref(limits), ctypes.sizeof(limits))
            and api.AssignProcessToJobObject(job, int(process._handle))):
        error = ctypes.get_last_error()
        api.CloseHandle(job)
        raise ctypes.WinError(error)
    return lambda: api.CloseHandle(job)


class Qwen:
    """Serialize warmup, generate and close. Only cancel may interrupt any of them."""

    def __init__(self, model: Path):
        self.model = model
        self._cancelled = Event()
        self._process = self._release_job = None
        self._key = secrets.token_hex(32)
        self._alias = secrets.token_hex(16)

    def _verified(self):
        with self.model.open("rb") as stream:
            if os.fstat(stream.fileno()).st_size != MODEL_SIZE:
                return False
            digest = hashlib.sha256()
            while chunk := stream.read(2 ** 20):
                if self._cancelled.is_set():
                    return False
                digest.update(chunk)
            return digest.hexdigest() == MODEL_SHA256

    def _launch(self, folder):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.bind((_HOST, 0))
            self._port = sock.getsockname()[1]
        command = [
            str(folder / _EXE), "-m", str(self.model.resolve()), "--offline",
            "--host", _HOST, "--port", str(self._port), "--alias", self._alias,
            "--device", "none", "--fit", "off", "-ngl", "0", "-np", "1", "-c", "2048",
            "-t", "3", "-tb", "3", "--threads-http", "2", "--timeout", "65",
            "--cache-ram", "0", "--no-cache-prompt", "--no-cache-idle-slots",
            "--no-context-shift", "--no-mmproj", "--no-ui", "--no-slots", "--log-disable",
        ]
        # Never inherit llama.cpp overrides for remote models, logging or listening.
        env = {k: v for k, v in os.environ.items() if k.upper() in
               {"SYSTEMROOT", "WINDIR", "PATH", "TEMP", "TMP", "USERPROFILE", "LOCALAPPDATA"}}
        env.update(LLAMA_API_KEY=self._key, OMP_NUM_THREADS="3")
        self._process = subprocess.Popen(
            command, cwd=folder, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW
            | subprocess.BELOW_NORMAL_PRIORITY_CLASS,
        )
        self._release_job = _own_process(self._process)

    def _alive(self):
        return (not self._cancelled.is_set() and self._process is not None
                and self._process.poll() is None)

    def _request(self, path, payload=None, *, timeout=0.2, auth=True):
        # HTTPConnection goes directly to loopback. No redirects or system proxy.
        conn = http.client.HTTPConnection(_HOST, self._port, timeout=timeout)
        try:
            headers = {"Content-Type": "application/json"}
            if auth:
                headers["Authorization"] = "Bearer " + self._key
            body = json.dumps(payload).encode() if payload is not None else None
            conn.request("POST" if body else "GET", path, body, headers)
            response = conn.getresponse()
            data = response.read(65536)
            result = json.loads(data) if response.status == 200 else None
            return response.status, result if isinstance(result, dict) else {}
        finally:
            conn.close()

    def warmup(self) -> bool:
        if self._cancelled.is_set() or self._process is not None:
            return self._alive()
        try:
            folder = runtime_dir()
            if not folder or not self._verified() or self._cancelled.is_set():
                return False
            self._launch(folder)
            deadline = monotonic() + 15
            while self._alive() and monotonic() < deadline:
                try:
                    if self._request("/health", auth=False)[0] == 200:
                        # Refuse an incompatible build with disabled authentication,
                        # or a different service that acquired the ephemeral port.
                        if self._request("/completion", {}, auth=False)[0] != 401:
                            break
                        models = self._request("/v1/models")[1].get("models")
                        if (isinstance(models, list) and len(models) == 1
                                and isinstance(models[0], dict)
                                and models[0].get("name") == self._alias and self._alive()):
                            return True
                        break
                except (OSError, http.client.HTTPException):
                    pass
                self._cancelled.wait(0.05)
        except _ERRORS:
            pass
        self.close()
        return False

    def generate(self, prompt: str, max_tokens: int) -> str:
        if not self._alive() or not prompt or not 1 <= max_tokens <= 640:
            return ""
        try:
            status, result = self._request("/completion", {
                "prompt": prompt, "n_predict": max_tokens, "temperature": 0, "cache_prompt": False,
            }, timeout=60 if max_tokens > 256 or len(prompt) > 1100 else 12)
            content = result.get("content")
            if (self._alive() and status == 200 and result.get("stop_type") == "eos"
                    and result.get("truncated") is False and isinstance(content, str)):
                return content.strip()
        except _ERRORS:
            self.cancel()
        return ""

    def cancel(self):
        self._cancelled.set()
        process = self._process
        if process is not None:
            try:
                process.terminate()
            except OSError:
                pass

    def close(self):
        self.cancel()
        if self._release_job:
            self._release_job()
            self._release_job = None
        if self._process is not None:
            self._process.wait(timeout=2)
            self._process = None
