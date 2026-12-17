#!/usr/bin/env python3
"""Audit the packaged offline audio files referenced by audio_manifest.json."""
from pathlib import Path
import json
import sys

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "app/src/main/assets/audio_manifest.json"


def main() -> int:
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    items = manifest.get("items", [])
    paths: dict[str, set[str]] = {"en_us": set(), "en_uk": set(), "zh": set()}
    missing: list[dict[str, str]] = []
    for item in items:
        word_id = item.get("wordId", "unknown")
        for key, bucket in (("us", "en_us"), ("uk", "en_uk")):
            voice = item.get(key) or {}
            for asset_key in ("word", "spelling"):
                path = voice.get(asset_key)
                if path:
                    paths[bucket].add(path)
                    if not (ROOT / "app/src/main/assets" / path).is_file():
                        missing.append({"wordId": word_id, "kind": f"{key}.{asset_key}", "path": path})
        zh_path = (item.get("zh") or {}).get("definitions")
        if zh_path:
            paths["zh"].add(zh_path)
            if not (ROOT / "app/src/main/assets" / zh_path).is_file():
                missing.append({"wordId": word_id, "kind": "zh.definitions", "path": zh_path})
        for index, example in enumerate(item.get("examples", []), start=1):
            for key, bucket in (("english", "en_us"), ("englishUk", "en_uk"), ("chinese", "zh")):
                path = example.get(key)
                if path:
                    paths[bucket].add(path)
                    if not (ROOT / "app/src/main/assets" / path).is_file():
                        missing.append({"wordId": word_id, "kind": f"example_{index}.{key}", "path": path})

    total = sum(map(len, paths.values()))
    present = total - len(missing)
    report = {
        "word_count": len(items),
        "unique_audio_paths": total,
        "present_files": present,
        "missing_files": len(missing),
        "coverage_percent": round(100 * present / total, 2) if total else 0,
        "by_voice": {key: {"expected": len(value), "present": sum((ROOT / "app/src/main/assets" / p).is_file() for p in value)} for key, value in paths.items()},
        "missing_sample": missing[:30],
    }
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if not missing else 2


if __name__ == "__main__":
    sys.exit(main())
