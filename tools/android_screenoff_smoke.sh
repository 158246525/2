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
    if node.get("package") != "com.wordrecall.app":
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
  python3 - "$tmp/screen.xml" <<'UI'
import sys
from xml.etree import ElementTree
for n in ElementTree.parse(sys.argv[1]).iter("node"):
    if n.get("text") or n.get("content-desc"):
        print(n.get("package"), n.get("text"), n.get("content-desc"), n.get("bounds"), n.get("enabled"))
UI
  echo "The fixture could not locate the visible enabled start control." >&2
  exit 1
fi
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
adb shell am start -a android.settings.SETTINGS >/dev/null
adb shell input keyevent KEYCODE_SLEEP
sleep 2
screen_off() {
   adb shell dumpsys power | grep -E 'mWakefulness=(Asleep|Dozing)|Display Power: state=OFF' > /dev/null
}
screen_off
adb logcat -c
advanced=0
for attempt in $(seq 1 50); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/playback.log"
  indexes="$(sed -n 's/.*playing queue=\([0-9][0-9]*\) step=.*/\1/p' "$tmp/playback.log" | sort -u | wc -l)"
  if [[ "$indexes" -ge 3 ]]; then advanced=1; break; fi
  sleep 1
done
cat "$tmp/playback.log"
test "$advanced" = 1
screen_off
adb shell dumpsys activity services com.wordrecall.app > "$tmp/service.log"
grep -q 'isForeground=true' "$tmp/service.log"
# Debug fixture only: these exposures must come from actual playback in the service,
# including words reached while the Activity is in the background.
adb shell run-as com.wordrecall.app cat shared_prefs/learning_progress_v1.xml > "$tmp/progress.xml"
python3 - "$tmp/progress.xml" <<'PY2'
import json
import sys
from xml.etree import ElementTree
stats = ElementTree.parse(sys.argv[1]).find("./string[@name='word_stats']")
assert stats is not None and stats.text
exposed = [key for key, row in json.loads(stats.text).items() if row.get("exposures", 0) > 0]
assert len(exposed) >= 2, exposed
PY2
echo "Passed: while offline and screen off, the foreground service advanced through three queue positions and recorded exposure for distinct words (silent MP3 fixtures only)."
