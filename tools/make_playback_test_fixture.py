#!/usr/bin/env python3
"""Prepare a never-distributed, four-word project copy with audible test tones."""
import json
import math
import re
import shutil
import struct
import subprocess
import sys
import wave
from pathlib import Path

source = Path(__file__).resolve().parents[1]
target = Path(sys.argv[1]).resolve()
assert target != source and not (target / "app").exists(), "Require a new fixture directory"
target.mkdir(parents=True, exist_ok=True)
for name in ("build.gradle.kts", "settings.gradle.kts", "gradle.properties"):
    shutil.copyfile(source / name, target / name)
shutil.copytree(source / "app", target / "app", ignore=shutil.ignore_patterns("build", ".gradle", "*.mp3"))
assets = target / "app/src/main/assets"
shutil.copytree(source / "app/src/main/assets/pauses", assets / "pauses", dirs_exist_ok=True)
manifest = json.loads((assets / "audio_manifest.json").read_text())
words = json.loads((assets / "data/words.json").read_text())
entries = manifest["items"][:4]
ids = {e["wordId"] for e in entries}
subset = [w for w in words if re.sub(r"[^a-z0-9]+", "-", w["word"].lower().strip()) in ids]
assert len(subset) == 4 and all(w["category"] == "gaokao" for w in subset)
manifest["items"] = entries
manifest["status"] = "test_fixture_not_for_distribution"
(assets / "audio_manifest.json").write_text(json.dumps(manifest, ensure_ascii=False))
(assets / "data/words.json").write_text(json.dumps(subset, ensure_ascii=False))
with wave.open(str(target / "fixture-tone.wav"), "wb") as output:
    output.setparams((1, 2, 24000, 0, "NONE", "not compressed"))
    output.writeframes(b"".join(
        struct.pack("<h", int(1800 * math.sin(2 * math.pi * 440 * n / 24000)))
        for n in range(24000)
    ))
tone = target / "fixture-tone.mp3"
subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-i", str(target / "fixture-tone.wav"),
                "-codec:a", "libmp3lame", "-y", str(tone)], check=True)
for e in entries:
    for paths in [e["us"], e["uk"], e["zh"], *e["examples"]]:
        for relative in paths.values():
            p = assets / relative
            p.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(tone, p)
