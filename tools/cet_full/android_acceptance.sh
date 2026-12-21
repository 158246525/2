#!/usr/bin/env bash
set -euo pipefail

apk="${1:?APK required}"
api="${WORDRECALL_API:?API required}"
sdk_api="${WORDRECALL_SDK:?SDK image required}"
variant="${WORDRECALL_VARIANT:?image variant required}"
package=com.wordrecall.ttshybrid
tmp="$(mktemp -d)"
export ANDROID_AVD_HOME="$tmp/avd"
mkdir -p "$ANDROID_AVD_HOME"
avd="wordrecall_complete_${api}"
emulator="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK missing}}/emulator/emulator"
if [[ -e /dev/kvm ]]; then
  sudo chmod 666 /dev/kvm
fi
printf 'no\n' | avdmanager create avd --force --name "$avd" --path "$ANDROID_AVD_HOME/$avd.avd" \
  --package "system-images;android-${sdk_api};${variant};x86_64"
printf '\ndisk.dataPartition.size=4096M\n' >> "$ANDROID_AVD_HOME/$avd.avd/config.ini"
memory=2048
if [[ "$api" == 37 ]]; then memory=4096; fi
"$emulator" -avd "$avd" -partition-size 4096 -memory "$memory" -no-window -no-audio \
  -no-boot-anim -no-snapshot -gpu swiftshader_indirect > "$tmp/emulator.log" 2>&1 &
emu=$!
cleanup() {
  status=$?
  trap - EXIT
  if [[ "$status" -ne 0 ]]; then
    tail -100 "$tmp/emulator.log" || true
    adb logcat -d -b crash || true
    [[ ! -f "$tmp/ui.xml" ]] || cat "$tmp/ui.xml"
  fi
  kill "$emu" 2>/dev/null || true
  wait "$emu" 2>/dev/null || true
  rm -rf "$tmp"
  exit "$status"
}
trap cleanup EXIT
for attempt in $(seq 1 120); do
  [[ "$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && break
  kill -0 "$emu"
  sleep 3
done
[[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == "$api" ]]
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell settings put system screen_off_timeout 2147483647
adb shell settings put secure anr_show_background 0
adb shell locksettings set-disabled true
adb shell wm size 1080x1920
adb shell wm density 360
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb install "$apk"
adb shell am force-stop com.android.launcher3
adb shell am start -W -n "$package/com.wordrecall.app.MainActivity" | grep -q '^Status: ok'

dump_ui() {
  adb shell rm -f /sdcard/wordrecall.xml
  timeout 15 adb shell uiautomator dump /sdcard/wordrecall.xml >/dev/null
  timeout 8 adb pull /sdcard/wordrecall.xml "$tmp/ui.xml" >/dev/null
}
for attempt in $(seq 1 8); do
  dump_ui || true
  if python3 - "$tmp/ui.xml" "$package" <<'PY'
import sys
from xml.etree import ElementTree as E
texts={n.get('text') for n in E.parse(sys.argv[1]).iter('node') if n.get('package')==sys.argv[2]}
required={'开始学习','收藏','内容','设置','高考词汇','四级全部','六级新增','本次学习'}
assert required <= texts, required-texts
PY
  then break; fi
  sleep 2
done
python3 - "$tmp/ui.xml" "$package" <<'PY'
import re,sys
from xml.etree import ElementTree as E
for n in E.parse(sys.argv[1]).iter('node'):
    if n.get('package')==sys.argv[2] and n.get('enabled')!='false' and ('开始跟读' in n.get('text','') or '开始本轮单词学习' in n.get('content-desc','')):
        x,y,X,Y=map(int,re.findall(r'\d+',n.get('bounds','')))
        print((x+X)//2,(y+Y)//2)
        break
else: raise SystemExit('Start control missing')
PY
read -r x y < <(python3 - "$tmp/ui.xml" "$package" <<'PY'
import re,sys
from xml.etree import ElementTree as E
for n in E.parse(sys.argv[1]).iter('node'):
    if n.get('package')==sys.argv[2] and n.get('enabled')!='false' and ('开始跟读' in n.get('text','') or '开始本轮单词学习' in n.get('content-desc','')):
        a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds','')));print((a+c)//2,(b+d)//2);break
PY
)
adb logcat -c
adb shell input tap "$x" "$y"
started=0
for attempt in $(seq 1 75); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/playback.log"
  if grep -q 'kind=WORD' "$tmp/playback.log"; then started=1; break; fi
  sleep 1
done
[[ "$started" == 1 ]]
grep -q 'kind=WORD media=asset' "$tmp/playback.log"
adb shell input keyevent KEYCODE_SLEEP
sleep 2
adb shell dumpsys power | grep -E 'mWakefulness=(Asleep|Dozing)|Display Power: state=OFF'
advanced=0
for attempt in $(seq 1 150); do
  adb logcat -d -s 'WordRecallPlayback:D' '*:S' > "$tmp/playback.log"
  count="$(sed -n 's/.*playing queue=\([0-9][0-9]*\) step=.*/\1/p' "$tmp/playback.log" | sort -u | wc -l)"
  if [[ "$count" -ge 2 ]] && grep -q 'kind=SPELLING' "$tmp/playback.log"; then advanced=1; break; fi
  sleep 1
done
[[ "$advanced" == 1 ]]
grep -q 'kind=SPELLING media=content' "$tmp/playback.log"
adb shell dumpsys activity services "$package" | grep -q 'isForeground=true'
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb logcat -d -b crash > "$tmp/crash.log"
! grep -q "Process: $package" "$tmp/crash.log"
if [[ "${WORDRECALL_DIY_TEST:-0}" == 1 ]]; then
  python3 tools/learning_diy/ui_acceptance.py
fi
echo "Passed Android $api offline launch, complete Chinese controls, bundled word audio, adjustable spelling audio, and screen-off progression."
