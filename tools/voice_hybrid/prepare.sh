#!/usr/bin/env bash
# Disposable synthetic voice candidate; no APK artifact is distributed.
set -euo pipefail
target="${1:?supply temp build directory}"
bash tools/voice_proof/prepare.sh "$target"
cp -a app/src/. "$target/app/src/"
cp -a tools/voice_hybrid/overlay/. "$target/"
sed -i 's/com.wordrecall.ttsproof/com.wordrecall.ttshybrid/' "$target/app/build.gradle.kts"
rm -f "$target/app/src/main/java/com/wordrecall/app/ModelProofActivity.kt"
gzip -dc tools/voice_hybrid/words.json.gz > "$target/app/src/main/assets/data/words.json"
gzip -dc tools/voice_hybrid/plans.json.gz > "$target/app/src/main/assets/offline_voice/plans.json"
for sid in 0 2; do
  bank="$target/app/src/main/assets/offline_voice/letters-$sid.wrlb"
  gzip -dc "$bank.gz" > "$bank"
  rm "$bank.gz"
done
python3 - "$target" <<'PY2'
from pathlib import Path
import hashlib
import json
import sys
assets=Path(sys.argv[1])/"app/src/main/assets"
expected=hashlib.sha256((assets/"audio_manifest.json").read_bytes()+(assets/"data/words.json").read_bytes()).hexdigest()
plans=json.loads((assets/"offline_voice/plans.json").read_text())
assert plans["source_sha256"]==expected and len(plans["entries"])==7028, "Stale or incomplete phoneme plans"
core=json.loads(Path("tools/voice_hybrid/core-glosses.json").read_text())
assert core["source_sha256"]==expected, "Mandarin gloss created from a different catalogue"
keys={"audio/zh/"+item["wordId"]+"/core.mp3" for item in json.loads((assets/"audio_manifest.json").read_text())["items"]}
assert len(keys)==502 and set(core["entries"])==keys and not keys&plans["entries"].keys()
assert all(item["sid"]==3 and item["phones"] and not item["spelling"] for item in core["entries"].values())
plans["entries"].update(core["entries"])
(assets/"offline_voice/plans.json").write_text(json.dumps(plans,ensure_ascii=False,separators=(",",":")))
PY2
