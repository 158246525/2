#!/usr/bin/env bash
set -euo pipefail
target="${1:?build directory}"
mkdir -p "$target/app/libs" "$target/app/src"
cp build.gradle.kts settings.gradle.kts gradle.properties "$target/"
cp app/build.gradle.kts "$target/app/"
cp -a app/src/. "$target/app/src/"
cp -a tools/voice_hybrid/overlay/. "$target/"
python3 - "$target/app/build.gradle.kts" <<'PY'
import sys
from pathlib import Path
p=Path(sys.argv[1])
s=p.read_text().replace('applicationId = "com.wordrecall.app"', 'applicationId = "com.wordrecall.ttshybrid"')
s=s.replace('versionCode = 1', 'versionCode = 2').replace('versionName = "0.1.0"', 'versionName = "0.2.0"')
s=s.replace('dependencies {', 'dependencies {\n    implementation(files("libs/sherpa-onnx-2.0.4.aar"))', 1)
p.write_text(s)
PY
curl -fLsS --retry 3 --max-time 300 https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar -o "$target/app/libs/sherpa-onnx-2.0.4.aar"
printf '%s  %s\n' 0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087 "$target/app/libs/sherpa-onnx-2.0.4.aar" | sha256sum -c -
