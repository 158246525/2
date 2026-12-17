#!/usr/bin/env bash
# Internal hybrid test: real synthetic output (not microphone recordings).
set -euo pipefail
tmp="$(mktemp -d)"
trap 'echo "Screen-off playback assertion failed at line $LINENO: $BASH_COMMAND" >&2; adb logcat -d -t 300 -s "WordRecallPlayback:D" "WordRecallLetters:D" "AndroidRuntime:E" "*:S" || true' ERR
trap 'adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true; rm -rf "$tmp"' EXIT
adb shell wm size 1080x1920
adb shell wm density 360
expected_english=en-us
if [[ "${WORDRECALL_API_LEVEL:-35}" == 37 ]]; then
  expected_english=en-uk
  # Persisted selection fixture for the English asset-routing check; still start playback via UI.
  adb shell am force-stop com.wordrecall.ttshybrid
  printf '%s\n' '<?xml version="1.0" encoding="utf-8"?><map><string name="default_accent">UK</string></map>' > "$tmp/accent.xml"
  adb shell "run-as com.wordrecall.ttshybrid sh -c 'mkdir -p shared_prefs && cat > shared_prefs/playback_options.xml'" < "$tmp/accent.xml"
fi
adb shell am start -W -n com.wordrecall.ttshybrid/com.wordrecall.app.MainActivity
for attempt in $(seq 1 8); do
  focus="$(timeout 8 adb shell dumpsys window | grep -m1 'mCurrentFocus' || true)"
  if [[ "$focus" == *"Application Not Responding: com.android.launcher3"* ]]; then
    echo "Dismiss background emulator Launcher3 ANR; do not dismiss app errors."
    adb shell am force-stop com.android.launcher3
    adb shell input keyevent KEYCODE_BACK
    adb shell am start -W -n com.wordrecall.ttshybrid/com.wordrecall.app.MainActivity
    sleep 2
  fi
  adb shell rm -f /sdcard/wordrecall-fixture.xml
  if ! timeout 15 adb shell uiautomator dump /sdcard/wordrecall-fixture.xml ||
     ! timeout 8 adb pull /sdcard/wordrecall-fixture.xml "$tmp/screen.xml" >/dev/null; then
    sleep 3
    continue
  fi
  if xy="$(python3 - "$tmp/screen.xml" <<'PY2'
import re
import sys
from xml.etree import ElementTree
for node in ElementTree.parse(sys.argv[1]).iter("node"):
    if node.get("package") != "com.wordrecall.ttshybrid":
        continue
    if node.get("enabled") != "false" and ("生成学习队列" in node.get("text", "") or "开始本轮单词学习" in node.get("content-desc", "")):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
        if x2>x1 and y2>y1:
            print((x1+x2)//2, (y1+y2)//2)
            break
else:
    sys.exit(1)
PY2
  )"; then
    break
  fi
  adb shell input swipe 500 1350 500 680 280
done
if [[ -z "${xy:-}" ]]; then
  echo "The Start control was not reachable; last emulator UI follows." >&2
  test ! -s "$tmp/screen.xml" || cat "$tmp/screen.xml" >&2
  exit 1
fi
read -r x y <<< "$xy"
adb logcat -c
adb shell input tap "$x" "$y"
started=0
for attempt in $(seq 1 55); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/playback.log"
  if grep -q 'playing queue=0 step=' "$tmp/playback.log"; then started=1; break; fi
  sleep 1
done
if [[ "$started" != 1 ]]; then adb logcat -d -b crash; cat "$tmp/playback.log"; exit 1; fi
adb shell am start -a android.settings.SETTINGS >/dev/null
adb shell input keyevent KEYCODE_SLEEP
sleep 2
screen_off() {
   adb shell dumpsys power | grep -E 'mWakefulness=(Asleep|Dozing)|Display Power: state=OFF' > /dev/null
}
screen_off
# Keep model usage and playback logs from the same run, including initial preparation.
advanced=0
for attempt in $(seq 1 170); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/playback.log"
  indexes="$(sed -n 's/.*playing queue=\([0-9][0-9]*\) step=.*/\1/p' "$tmp/playback.log" | sort -u | wc -l)"
  if [[ "$indexes" -ge 3 ]]; then advanced=1; break; fi
  sleep 1
done
cat "$tmp/playback.log"
if [[ "$advanced" != 1 ]]; then
  echo "Expected playback at three queue positions"
  timeout 10 adb shell dumpsys media_session | grep -A 14 -B 5 'com.wordrecall.ttshybrid' || true
  timeout 10 adb shell dumpsys audio | grep -A 20 -B 3 -E 'Audio Focus|wordrecall' | head -100 || true
  exit 1
fi
grep -q "playing queue=0 step=0 kind=WORD media=asset voice=$expected_english" "$tmp/playback.log"
grep -q 'playing queue=0 step=1 kind=CORE_GLOSS media=asset voice=zh' "$tmp/playback.log"
echo "Passed: $expected_english and fixed Mandarin core gloss played from bundled offline assets."
grep -q 'playing queue=0 step=2 kind=BREATH' "$tmp/playback.log"
grep -q 'playing queue=1 step=1 kind=CORE_GLOSS' "$tmp/playback.log"
if grep -q 'kind=RECALL' "$tmp/playback.log"; then
  echo "Default follow-along must not ask for active recall"
  exit 1
fi
echo "Passed: the default follow-along played adjacent English and Mandarin glosses, with no recall steps."
screen_off
adb shell dumpsys activity services com.wordrecall.ttshybrid > "$tmp/service.log"
grep -q 'isForeground=true' "$tmp/service.log" || { echo "No foreground playback service"; cat "$tmp/service.log"; exit 1; }
# Debug fixture only: these exposures must come from actual playback in the service,
# including words reached while the Activity is in the background.
adb shell run-as com.wordrecall.ttshybrid cat shared_prefs/learning_progress_v1.xml > "$tmp/progress.xml"
python3 - "$tmp/progress.xml" <<'PY2'
import json
import sys
from xml.etree import ElementTree
stats = ElementTree.parse(sys.argv[1]).find("./string[@name='word_stats']")
assert stats is not None and stats.text
exposed = [key for key, row in json.loads(stats.text).items() if row.get("exposures", 0) > 0]
assert len(exposed) >= 2, exposed
PY2
adb shell run-as com.wordrecall.ttshybrid ls cache/synthetic_speech_v1 > "$tmp/files.txt"
sed 's/\r$//' "$tmp/files.txt" | grep -E '^[a-f0-9]{64}[.]wav$' > "$tmp/wavs.txt" || true
# Pre-rendered MP3s leave no WAV cache. Verify both routes were actually played
# with the intended source and that dynamic spelling produced a completed file.
grep -q 'playing queue=0 step=.*kind=SPELLING media=content' "$tmp/playback.log"
if [[ "${WORDRECALL_EXPECT_FULL_GLOSS_BANK:-0}" == 1 ]]; then
  grep -q 'playing queue=0 step=.*kind=MEANING media=asset' "$tmp/playback.log"
  echo "Passed: the full Mandarin meaning used offline bundled audio."
  required_wavs=1
else
  grep -q 'playing queue=0 step=.*kind=MEANING media=content' "$tmp/playback.log"
  required_wavs=2
fi
if (( $(wc -l < "$tmp/wavs.txt") < required_wavs )); then
  echo "Missing completed cache entries for actually played dynamic clips"
  cat "$tmp/files.txt"
  exit 1
fi
while IFS= read -r wave; do
  adb exec-out run-as com.wordrecall.ttshybrid cat "cache/synthetic_speech_v1/$wave" > "$tmp/$wave"
done < "$tmp/wavs.txt"
python3 - "$tmp" <<'WAV'
from array import array
from pathlib import Path
import sys
import wave
for path in Path(sys.argv[1]).glob("*.wav"):
    with wave.open(str(path), "rb") as f:
        assert f.getframerate() >= 16000 and f.getsampwidth() == 2 and f.getnchannels() == 1, path.name
        samples = array("h", f.readframes(f.getnframes()))
        assert len(samples) >= f.getframerate() / 10 and max(map(abs, samples)) > 300, path.name
WAV
adb logcat -d -s 'WordRecallLetters:D' '*:S' > "$tmp/letters.log"
if ! grep -q 'Using packaged 26-letter bank' "$tmp/letters.log"; then
  echo "No full spelling clip used the packaged letter bank"
  cat "$tmp/letters.log"
  exit 1
fi
echo "Passed: offline foreground audio service played three queue positions with screen off and saved non-silent synthesized speech to app-private storage."
