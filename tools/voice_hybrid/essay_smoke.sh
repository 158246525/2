#!/usr/bin/env bash
# Synthetic candidate only, on a disposable offline emulator.
set -euo pipefail
pkg=com.wordrecall.ttshybrid
activity="$pkg/com.wordrecall.app.MainActivity"
tmp="$(mktemp -d)"
trap 'adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true; rm -rf "$tmp"' EXIT
adb shell pm clear "$pkg" | grep -q Success
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell am start -W -n "$activity" | grep -q 'Status: ok'

tap_target() {
  local type="$1" val="$2" xy=""
  for a in $(seq 1 8); do
    adb shell rm -f /sdcard/essay-smoke.xml
    if timeout 15 adb shell uiautomator dump /sdcard/essay-smoke.xml >/dev/null 2>&1 &&
       timeout 8 adb pull /sdcard/essay-smoke.xml "$tmp/ui.xml" >/dev/null 2>&1 &&
       xy="$(python3 - "$tmp/ui.xml" "$type" "$val" "$pkg" <<'PY'
import re
import sys
from xml.etree import ElementTree
nodes = [n for n in ElementTree.parse(sys.argv[1]).iter("node")
         if n.get("package") == sys.argv[4] and n.get("enabled") != "false"]
mode, token = sys.argv[2:4]
if mode == "field":
    found = [n for n in nodes if n.get("class") == "android.widget.EditText"]
    n = found[int(token)] if len(found) > int(token) else None
else:
    n = next((n for n in nodes for a in ("text","content-desc")
              if n.get(a, "") == token or (mode == "prefix" and n.get(a, "").startswith(token))), None)
assert n is not None
x, y, X, Y = map(int, re.findall(r"\d+", n.get("bounds", "")))
assert X > x and Y > y
print((x+X)//2, (y+Y)//2)
PY
       )"; then
      read -r x y <<< "$xy"
      adb shell input tap "$x" "$y"
      return 0
    fi
    sleep 1
  done
  if [[ -f "$tmp/ui.xml" ]]; then
    python3 - "$tmp/ui.xml" "$pkg" <<'VIEW'
import sys
from xml.etree import ElementTree
for node in ElementTree.parse(sys.argv[1]).iter("node"):
    if node.get("package") == sys.argv[2] and (node.get("text") or node.get("content-desc")):
        print(node.get("text"), node.get("content-desc"), node.get("bounds"), node.get("enabled"))
VIEW
  fi
  echo "Essay UI target unavailable: $type $val" >&2
  return 1
}
tap_target exact '内容'
tap_target prefix '作文'
tap_target field 0
adb shell input text 'Offline%sproof'
tap_target field 1
adb shell input text 'The%sdogs%sran%sacross%sthe%sgarden%sand%sstopped%snear%sthe%sold%shouse.%sThis%sis%sa%sshort%sEnglish%sessay%swith%stwo%ssentences.'
adb shell input keyevent KEYCODE_BACK
tap_target exact '保存作文'
tap_target exact '逐句学习'
adb logcat -c
tap_target exact '朗读当前作文'
for a in $(seq 1 65); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/before.log"
  if grep -q 'playing queue=0 step=0' "$tmp/before.log"; then break; fi
  sleep 1
done
grep -q 'playing queue=0 step=0' "$tmp/before.log"
! grep -q 'playing queue=1 step=0' "$tmp/before.log"
adb shell am start -a android.settings.SETTINGS >/dev/null
adb shell input keyevent KEYCODE_SLEEP
sleep 1
screen_off() { adb shell dumpsys power | grep -E 'mWakefulness=(Asleep|Dozing)|Display Power: state=OFF' >/dev/null; }
screen_off
for a in $(seq 1 80); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/after.log"
  if grep -q 'playing queue=1 step=0' "$tmp/after.log"; then break; fi
  sleep 1
done
cat "$tmp/after.log"
grep -q 'playing queue=1 step=0' "$tmp/after.log"
screen_off
adb shell run-as "$pkg" ls cache/synthetic_speech_v1 > "$tmp/essay_audio.txt"
test "$(grep -c '[.]wav$' "$tmp/essay_audio.txt")" -ge 2
while IFS= read -r f; do
  case "$f" in
    *.wav)
      adb exec-out run-as "$pkg" cat "cache/synthetic_speech_v1/$f" > "$tmp/clip.wav"
      python3 - "$tmp/clip.wav" <<'PY'
from array import array
import sys
import wave
with wave.open(sys.argv[1], "rb") as f:
    assert f.getnframes() > f.getframerate() / 10 and f.getsampwidth() == 2
    samples = array("h", f.readframes(f.getnframes()))
    assert max(map(abs, samples)) > 300
PY
    ;;
  esac
done < "$tmp/essay_audio.txt"
echo "Passed: a locally imported essay produced audible offline speech and advanced to the second sentence with the display off."
