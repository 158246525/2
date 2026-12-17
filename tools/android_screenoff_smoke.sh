#!/usr/bin/env bash
# Run inside an existing offline Android emulator; fixture APK only.
set -euo pipefail
apk="${1:?pass the playback test fixture APK}"
tmp="$(mktemp -d)"
trap 'adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true; rm -rf "$tmp"' EXIT
adb uninstall com.wordrecall.app >/dev/null 2>&1 || true
adb install "$apk"
adb shell wm size 1080x1920
adb shell wm density 360
adb shell am start -W -n com.wordrecall.app/.MainActivity
for attempt in $(seq 1 8); do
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
    if node.get("text", "").startswith("生成学习队列"):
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
test -n "${xy:-}"
read -r x y <<< "$xy"
adb logcat -c
adb shell input tap "$x" "$y"
started=0
for attempt in $(seq 1 20); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/playback.log"
  if grep -q 'playing queue=0 step=' "$tmp/playback.log"; then started=1; break; fi
  sleep 1
done
if [[ "$started" != 1 ]]; then adb logcat -d -b crash; cat "$tmp/playback.log"; exit 1; fi
adb shell input keyevent KEYCODE_HOME
adb shell input keyevent KEYCODE_SLEEP
sleep 2
screen_off() {
   adb shell dumpsys power | grep -E 'mWakefulness=(Asleep|Dozing)|Display Power: state=OFF' > /dev/null
}
screen_off
adb logcat -c
advanced=0
for attempt in $(seq 1 33); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/playback.log"
  indexes="$(sed -n 's/.*playing queue=\([0-9][0-9]*\) step=.*/\1/p' "$tmp/playback.log" | sort -u | wc -l)"
  if [[ "$indexes" -ge 2 ]]; then advanced=1; break; fi
  sleep 1
done
cat "$tmp/playback.log"
test "$advanced" = 1
screen_off
adb shell dumpsys activity services com.wordrecall.app > "$tmp/service.log"
grep -q 'isForeground=true' "$tmp/service.log"
echo "Passed: the offline MediaSession advanced through distinct queue words with the app backgrounded and display off (silent MP3 fixtures only)."
