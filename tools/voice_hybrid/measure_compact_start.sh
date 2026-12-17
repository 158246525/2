#!/usr/bin/env bash
# Disposable x86_64 acceptance probe. Player-entry timestamps are not audible latency.
set -euo pipefail
pkg="${WORDRECALL_PACKAGE:-com.wordrecall.ttshybrid}"
tmp="$(mktemp -d)"
previous_font="$(adb shell settings get system font_scale | tr -d '\r')"
cleanup() {
  adb shell wm size 1080x1920
  adb shell wm density 360
  if [[ "$previous_font" == null ]];then adb shell settings delete system font_scale; else adb shell settings put system font_scale "$previous_font"; fi
  rm -rf "$tmp"
}
trap cleanup EXIT
adb shell pm clear "$pkg" | grep -q Success
adb shell wm size 720x1280
adb shell wm density 320
for size in 1.0 1.2; do
  adb shell settings put system font_scale "$size"
  adb shell am force-stop "$pkg"
  adb shell am start -W -n "$pkg/com.wordrecall.app.MainActivity" | grep -q 'Status: ok'
  xy=""
  for ((attempt=0; attempt<8; attempt++)); do
    adb shell rm -f /sdcard/wordrecall-compact.xml
    if timeout 12 adb shell uiautomator dump /sdcard/wordrecall-compact.xml >/dev/null 2>&1 &&
      timeout 5 adb pull /sdcard/wordrecall-compact.xml "$tmp/compact.xml" >/dev/null 2>&1 &&
      xy="$(python3 - "$tmp/compact.xml" "$pkg" <<'FIND'
import re,sys
from xml.etree import ElementTree as ET
for n in ET.parse(sys.argv[1]).iter('node'):
    if n.get('package')!=sys.argv[2] or n.get('enabled')=='false':
        continue
    names=[n.get('text',''),n.get('content-desc','')]
    if any('开始跟读' in s or '开始本轮单词学习' in s for s in names):
        x,y,X,Y=map(int,re.findall(r'\d+',n.get('bounds','')))
        if X>x and Y>y:
            print((x+X)//2,(y+Y)//2)
            break
else:
    raise SystemExit(1)
FIND
      )"; then break; fi
    sleep 1
  done
  if [[ -z "$xy" ]]; then
    echo "FAIL: compact 360x640 dp at font scale $size cannot start without a swipe." >&2
    exit 1
  fi
  echo "PASS: compact 360x640 dp at font scale $size has visible Start without swiping."
done
read -r x y <<< "$xy"
adb logcat -c
adb shell "log -t WordRecallMeasure START_BUTTON_TAP; input tap $x $y"
for ((attempt=0; attempt<55; attempt++)); do
  adb logcat -d -v epoch -s 'WordRecallMeasure:I' 'WordRecallPlayback:D' '*:S' > "$tmp/log"
  if grep -q 'playing queue=0 step=1 kind=CORE_GLOSS' "$tmp/log"; then break; fi
  sleep 1
done
python3 - "$tmp/log" "${WORDRECALL_EXPECT_CORE_BANK:-0}" <<'READ'
from decimal import Decimal
from pathlib import Path
import re, sys
lines=Path(sys.argv[1]).read_text().splitlines()
def first(text):
    time=next(re.match(r"\s*([0-9]+\.[0-9]+)",line) for line in lines if text in line)
    if time is None: raise ValueError(f"Epoch timestamp missing for {text}")
    return Decimal(time.group(1))
tap=first('START_BUTTON_TAP')
word=first('playing queue=0 step=0 kind=WORD')
gloss=first('playing queue=0 step=1 kind=CORE_GLOSS')
assert tap <= word <= gloss
if sys.argv[2] == "1":
    for kind in ("WORD", "CORE_GLOSS"):
        hits=[line for line in lines if f"kind={kind} media=asset" in line and "playing queue=0 step=" in line]
        assert hits, f"Expected packaged audio for {kind}"
    print("Passed: first word and Mandarin gloss played from bundled audio, not local synthesis.")
print(f"cold tap to first player step: {1000*(word-tap):.0f} ms")
print(f"first word to gloss player step (includes speech): {1000*(gloss-word):.0f} ms")
READ
