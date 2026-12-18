#!/usr/bin/env python3
"""Audit a prepared assets directory or the built APK."""
from __future__ import annotations

import gzip
import json
import sys
from collections import Counter
from pathlib import Path
from zipfile import ZipFile


class Reader:
    def __init__(self, source: str):
        self.path = Path(source)
        self.zip = ZipFile(self.path) if self.path.is_file() else None

    def read(self, name: str) -> bytes:
        return self.zip.read("assets/" + name) if self.zip else (self.path / name).read_bytes()

    def exists(self, name: str) -> bool:
        if self.zip:
            try:
                return self.zip.getinfo("assets/" + name).file_size > 0
            except KeyError:
                return False
        return (self.path / name).is_file() and (self.path / name).stat().st_size > 0


def main() -> None:
    data = Reader(sys.argv[1])
    words = json.loads(data.read("data/words.json"))
    manifest = json.loads(data.read("audio_manifest.json"))["items"]
    plans = json.loads(data.read("offline_voice/plans.json"))["entries"]
    by_id = {row["id"]: row for row in words}
    if len(by_id) != len(words) or {row["wordId"] for row in manifest} != set(by_id):
        raise SystemExit("Catalogue and manifest IDs differ")
    counts = Counter(level for row in words for level in row["levels"])
    expected = {"gaokao": 502, "cet4": 4025, "cet6": 1253}
    if {key: counts[key] for key in expected} != expected:
        raise SystemExit(f"Wrong level counts: {counts}")
    if not all(row["definitions"] and row["phonetic"] for row in words):
        raise SystemExit("A word lacks a Chinese definition or phonetic transcription")
    missing = []
    for row in manifest:
        routes = [row["us"]["word"], row["us"]["spelling"], row["uk"]["word"], row["uk"]["spelling"], row["zh"]["definitions"]]
        if any(route not in plans for route in routes):
            missing.append(row["wordId"] + ":plan")
        for route in (row["us"]["word"], row["uk"]["word"], row["zh"]["definitions"]):
            if not data.exists(route):
                missing.append(route)
    for sid in (3, 16, 21, 26):
        if not data.exists(f"offline_voice/letters-{sid}.wrlb"):
            missing.append(f"letters-{sid}")
    for name in ("offline_voice/model.int8.onnx", "offline_voice/voices.bin", "english_voice/model.int8.onnx", "english_voice/voices.bin"):
        if not data.exists(name):
            missing.append(name)
    if missing:
        raise SystemExit(f"Missing {len(missing)} packaged assets: {missing[:12]}")
    original = json.loads(gzip.decompress(data.read("data/original_daily.json.gz")))
    if len(original) < 1500 or len({row[0] for row in original}) != 502:
        raise SystemExit("Original HTML daily sentence bank is incomplete")
    print(json.dumps({"entries": len(words), "counts": expected, "spokenClips": len(manifest) * 3, "speechPlans": len(plans), "originalDailySentences": len(original)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
