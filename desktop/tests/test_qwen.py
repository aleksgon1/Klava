"""By default no sockets, subprocesses or models are needed."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

from lad import qwen


class QwenTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.model = Path(temp.name) / "модель.gguf"
        self.editor = qwen.Qwen(self.model)

    def test_size_and_hash_before_launch(self):
        self.model.write_bytes(b"test")
        with patch.object(qwen, "runtime_dir", return_value=self.model.parent), \
                patch.object(self.editor, "_launch") as launch:
            self.assertFalse(self.editor.warmup())
            with patch.object(qwen, "MODEL_SIZE", 4):
                self.assertFalse(self.editor.warmup())
                digest = hashlib.sha256(b"test").hexdigest()
                with patch.object(qwen, "MODEL_SHA256", digest):
                    self.assertTrue(self.editor._verified())
                    self.model.write_bytes(b"fail")
                    self.assertFalse(self.editor._verified())
            launch.assert_not_called()

    def test_frozen_runtime_ignores_environment(self):
        base = self.model.parent
        (base / "llama-server.exe").touch()
        with patch.object(sys, "platform", "win32"), patch.object(sys, "frozen", True, create=True), \
                patch.object(sys, "_MEIPASS", str(base), create=True), \
                patch.dict(os.environ, KLAVDIA_LLAMA_DIR=str(base)):
            self.assertIsNone(qwen.runtime_dir())
            (base / "llama").mkdir()
            (base / "llama" / "llama-server.exe").touch()
            self.assertEqual(base / "llama", qwen.runtime_dir())

    def _process(self):
        p = self.editor._process = Mock()
        p.poll.return_value = None
        self.editor._port = 12345
        return p

    def test_refuse_unprotected_or_unexpected_service(self):
        for auth_status in (200, 401):
            editor = qwen.Qwen(self.model)
            p = Mock()
            p.poll.return_value = None
            with patch.object(qwen, "runtime_dir", return_value=self.model.parent), \
                    patch.object(editor, "_verified", return_value=True), \
                    patch.object(editor, "_launch", side_effect=lambda _: setattr(editor, "_process", p)), \
                    patch.object(editor, "_request", side_effect=[
                        (200, {}), (auth_status, {}), (200, {"models": [{"name": "other"}]}),
                    ]):
                self.assertFalse(editor.warmup())
                p.terminate.assert_called_once()
                self.assertEqual("", editor.generate("test", 48))

    def test_independent_requests_with_no_truncated_answers(self):
        self._process()
        with patch.object(qwen.http.client, "HTTPConnection") as connect:
            connection = connect.return_value
            response = connection.getresponse.return_value
            response.status = 200
            for stop, truncated, expected in (("eos", False, "ну"), ("limit", False, ""),
                                              ("eos", True, "")):
                response.read.return_value = json.dumps({
                    "content": " ну ", "stop_type": stop, "truncated": truncated,
                }).encode()
                self.assertEqual(expected, self.editor.generate("test", 48))
                self.assertEqual(("127.0.0.1", 12345), connect.call_args.args)
                method, path, body, headers = connection.request.call_args.args
                self.assertEqual(("POST", "/completion"), (method, path))
                self.assertEqual("Bearer " + self.editor._key, headers["Authorization"])
                self.assertEqual({"prompt": "test", "n_predict": 48, "temperature": 0,
                                  "cache_prompt": False}, json.loads(body))
            self.assertEqual(3, connection.close.call_count)

    def test_cancel_does_not_wait_and_invalidates_inflight_reply(self):
        p = self._process()
        def interrupted(*args, **kwargs):
            self.editor.cancel()
            return 200, {"content": "ну", "stop_type": "eos", "truncated": False}
        with patch.object(self.editor, "_request", side_effect=interrupted):
            self.assertEqual("", self.editor.generate("test", 48))
        p.terminate.assert_called_once()
        p.wait.assert_not_called()
        self.assertFalse(self.editor.warmup())
        self.editor.close()
        p.wait.assert_called_once()

    @unittest.skipUnless(os.environ.get("KLAVDIA_QWEN_TEST_MODEL"), "Local GGUF not configured")
    def test_real_runtime_reuses_one_worker_and_stops(self):
        from lad.concise import _PROMPT, _ASSISTANT

        editor = qwen.Qwen(Path(os.environ["KLAVDIA_QWEN_TEST_MODEL"]))
        self.addCleanup(editor.close)
        self.assertTrue(editor.warmup())
        p = editor._process
        for text in ("Мы приедем в 15:30.", "Я как бы хотел уточнить."):
            self.assertTrue(editor.generate(_PROMPT + text + _ASSISTANT, 48))
            self.assertIs(editor._process, p)
        editor.close()
        self.assertIsNotNone(p.poll())
