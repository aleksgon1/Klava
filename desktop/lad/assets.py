"""Only the model and dictionary files used by desktop dictation."""
import sys
from pathlib import Path

ASSETS = (Path(sys._MEIPASS) / "assets" if getattr(sys, "frozen", False)
          else Path(__file__).resolve().parents[2] / "app/src/main/assets")
STREAM = ASSETS / "stream"
PREDICT = ASSETS / "predict"
MODEL = ("tokens.e2e.txt", "v4_rnnt_640ms_stream_frontend.onnx",
         "v4_rnnt_640ms_stream_step.int8.onnx", "v4_rnnt_640ms_e2e_decoder.onnx",
         "v4_rnnt_640ms_e2e_joint.onnx")
WORDS = ("swipe.bin", "ru.tsv", "en.tsv", "ru.extra.tsv", "en.extra.tsv",
         "ru.klx", "en.klx", "ru.bin", "en.bin")
