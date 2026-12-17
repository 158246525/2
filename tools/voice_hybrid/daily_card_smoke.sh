#!/usr/bin/env bash
# On a disposable emulator, verify the real packaged daily card and persistent favorites.
set -euo pipefail
pkg=com.wordrecall.ttshybrid
activity="$pkg/com.wordrecall.app.MainActivity"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
# Isolate feature validation from the compact-layout scenario in the other smokes.
adb shell wm size 1080x2400
adb shell wm density 320
adb shell pm clear "$pkg" | grep -q Success
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
# Add only UI preferences to make a repeatable one-word session; use packaged content.
adb shell run-as "$pkg" mkdir -p shared_prefs
adb shell -T "run-as $pkg sh -c 'cat > shared_prefs/playback_options.xml'" <<'PREFS'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><int name="count" value="1" /><boolean name="shuffle" value="false" /></map>
PREFS
adb shell am start -W -n "$activity" | grep -q 'Status: ok'
ui() {
  local mode="$1" target="$2" method="${3:-static}" xy
  for ((attempt=0;attempt<8;attempt++)); do
    adb shell rm -f /sdcard/wordrecall-daily.xml
    if timeout 15 adb shell uiautomator dump /sdcard/wordrecall-daily.xml >/dev/null 2>&1 &&
       timeout 8 adb pull /sdcard/wordrecall-daily.xml "$tmp/screen.xml" >/dev/null 2>&1 &&
       xy="$(python3 - "$tmp/screen.xml" "$target" "$pkg" <<'MATCH'
import re,sys
from xml.etree import ElementTree as ET
matches=[]
for n in ET.parse(sys.argv[1]).iter('node'):
    if n.get('package') != sys.argv[3] or n.get('enabled') == 'false':
        continue
    target=sys.argv[2]
    names=[n.get(att,'') for att in ('text','content-desc')]
    if (target in names if target in {'收藏','开始学习'} else any(target in name for name in names)):
        x,y,X,Y=map(int,re.findall(r'\d+',n.get('bounds','')))
        if X>x and Y>y:
            matches.append(((x+X)//2,(y+Y)//2))
if not matches:
    raise SystemExit(1)
nav = sys.argv[2] in {'收藏','开始学习'}
print(*(max(matches, key=lambda p:p[1]) if nav else matches[0]))
MATCH
       )"; then
      if [[ "$mode" == tap ]]; then read -r x y <<< "$xy"; adb shell input tap "$x" "$y"; fi
      return 0
    fi
    if [[ "$method" == scroll ]]; then adb shell input swipe 540 1770 540 990 320; fi
    sleep 1
  done
  echo "Daily UI target unavailable: $target" >&2
  [[ ! -f "$tmp/screen.xml" ]] || grep -o 'text="[^"]*"' "$tmp/screen.xml" | head -80 >&2 || true
  return 1
}
selected_card() {
  adb exec-out run-as "$pkg" cat shared_prefs/daily_card_rotation_v1.xml |
    python3 -c 'from xml.etree import ElementTree as E;import sys
x=E.parse(sys.stdin).find("./string[@name=\x27abandon\x27]")
assert x is not None and x.text in {"abandon-wordnet-i32883","abandon-wordnet-i32884"}
print(x.text)'
}
card_text() {
  case "$1" in
    abandon-wordnet-i32883) ui check 'Choosing to abandon a claim' scroll; ui check '决定放弃一项主张' scroll ;;
    abandon-wordnet-i32884) ui check 'A driver may abandon a car' scroll; ui check '司机可能把车留在原地' scroll ;;
  esac
}
adb logcat -c
ui tap '开始跟读 · 1 词' scroll
ui check '查看每日一句'
before="$(selected_card)"
# Wait for natural playback to enter the second position of the same one-word group.
advanced=0
for ((attempt=0;attempt<60;attempt++)); do
  log="$(adb logcat -d -s 'WordRecallPlayback:D' '*:S')"
  if grep -q 'playing queue=1 step=0 kind=WORD' <<<"$log"; then advanced=1; break; fi
  sleep 2
done
test "$advanced" = 1
# Pause through the actual Media3 session. A touch coordinate obtained while
# content is changing can hit another control before Android processes it.
adb shell cmd media_session dispatch pause
ui check '继续' scroll
test "$before" = "$(selected_card)"
echo "Passed: daily card remains stable when the same word repeats automatically."
ui tap '查看每日一句'
ui check '每日一句 · 新知'
card_text "$before"
ui check 'Open English WordNet' scroll
ui tap '☆ 收藏本句' scroll
ui check '★ 已收藏' scroll
ui tap '关闭每日一句'
# The bottom bar is fixed; the ★ card button doesn't match this label.
ui tap '收藏'
card_text "$before"
ui check 'Open English WordNet' scroll
ui tap '开始学习'
ui tap '查看每日一句'
ui check '每日一句 · 新知'
after="$(selected_card)"
test "$before" != "$after"
card_text "$after"
ui check 'Open English WordNet' scroll
ui check '☆ 收藏本句' scroll
adb shell am force-stop "$pkg"
adb shell am start -W -n "$activity" | grep -q 'Status: ok'
ui tap '收藏'
card_text "$before"
ui check 'Open English WordNet' scroll
ui check '★ 已收藏' scroll
echo "Passed: packaged bilingual daily cards remain stable on automatic same-word repeat, rotate on re-entry, show attribution and keep the favorite after process restart."
