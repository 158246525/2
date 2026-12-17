#!/usr/bin/env bash
# Internal engineering build only; never uploaded or installed on a user device.
set -euo pipefail
out="${1:?proof directory required}"
mkdir -p "$out/app/"{libs,src/main/assets/offline_voice,src/main/java/com/wordrecall/app}
cp ./build.gradle.kts ./settings.gradle.kts ./gradle.properties "$out/"
cp app/build.gradle.kts "$out/app/"
cp tools/voice_proof/AndroidManifest.xml "$out/app/src/main/AndroidManifest.xml"
cp tools/voice_proof/ModelProofActivity.kt "$out/app/src/main/java/com/wordrecall/app/"
sed -i 's/applicationId = "com.wordrecall.app"/applicationId = "com.wordrecall.ttsproof"/; s/^dependencies {/dependencies {\n    implementation(files("libs\/sherpa-onnx-2.0.4.aar"))/' "$out/app/build.gradle.kts"
(
  cd "$out"
  curl --fail --silent --show-error --location --retry 1 --max-time 180 https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar -o app/libs/sherpa-onnx-2.0.4.aar
  curl --fail --silent --show-error --location --retry 1 --max-time 180 https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_1.tar.bz2 -o model.tar.bz2
  sha256sum -c <<'SUM'
0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087  app/libs/sherpa-onnx-2.0.4.aar
259c9c8bc906d6078e4e0570421885dabb68b539c2f970fcbb890a58eeaf3e9c  model.tar.bz2
SUM
  model_base=kokoro-int8-multi-lang-v1_1
  tar --extract --bzip2 --file model.tar.bz2 --directory app/src/main/assets/offline_voice --strip-components=1     "$model_base/model.int8.onnx" "$model_base/voices.bin" "$model_base/tokens.txt" "$model_base/lexicon-us-en.txt" "$model_base/lexicon-gb-en.txt" "$model_base/LICENSE"
  rm -f model.tar.bz2
)
