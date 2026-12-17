#!/usr/bin/env bash
# Verify the debug APK launches and exposes the Chinese study controls without network.
set -euo pipefail
if [[ ! -c /dev/kvm ]]; then
  echo "This CI host has no KVM; offline startup test did not run." >&2
  exit 1
fi
if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then
  sudo setfacl -m "u:$(id -un):rw" /dev/kvm
fi
api_level="${WORDRECALL_API_LEVEL:-31}"
case "$api_level" in 31|35) ;; *) echo "Unsupported test API level: $api_level" >&2; exit 1;; esac
avd="wordrecall_api${api_level}"
partition_mib=3072
if [[ "$api_level" = 31 ]]; then partition_mib=2048; fi
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export ANDROID_AVD_HOME="$tmp/avd"
mkdir -p "$ANDROID_AVD_HOME"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK location missing}}"
emulator="$sdk/emulator/emulator"
test -x "$emulator"
printf "no\n" | avdmanager create avd --force --name "$avd" --path "$ANDROID_AVD_HOME/$avd.avd" --package "system-images;android-${api_level};default;x86_64"
if ! "$emulator" -list-avds | grep -Fxq "$avd"; then
  avdmanager list avd >&2
  ls -la "$ANDROID_AVD_HOME" >&2
  echo "Emulator could not find the AVD created for this job." >&2
  exit 1
fi
# A fresh API 35 AVD otherwise reserves 12 GiB, more than the CI runner has free.
avd_config="$ANDROID_AVD_HOME/$avd.avd/config.ini"
test -s "$avd_config"
sed -i '/^disk[.]dataPartition[.]size[[:space:]]*=/d' "$avd_config"
printf '\ndisk.dataPartition.size=%sM\n' "$partition_mib" >> "$avd_config"
df -h "$ANDROID_AVD_HOME"
"$emulator" -avd "$avd" -partition-size "$partition_mib" -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 2048 > "$tmp/emulator.log" 2>&1 &
emu=$!
cleanup() {
  local status=$?
  trap - EXIT
  if [[ "$status" -ne 0 ]]; then
    tail -80 "$tmp/emulator.log" >&2 || true
    timeout 10 adb shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mShowingLockscreen' >&2 || true
    timeout 15 adb logcat -d -b crash >&2 || true
  fi
  kill "$emu" 2>/dev/null || true
  for ((attempt=0; attempt<20; attempt++)); do
    kill -0 "$emu" 2>/dev/null || break
    sleep .25
  done
  kill -KILL "$emu" 2>/dev/null || true
  wait "$emu" 2>/dev/null || true
  rm -rf "$tmp" || echo "The runner will remove the temporary emulator directory." >&2
  exit "$status"
}
trap cleanup EXIT
booted=0
for ((attempt=0; attempt<100; attempt++)); do
  kill -0 "$emu" 2>/dev/null || { echo "Emulator exited before Android booted" >&2; exit 1; }
  if [[ "$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then
    booted=1
    break
  fi
  sleep 3
done
test "$booted" = 1
adb shell svc wifi disable
adb shell svc data disable
# Device-only setup: keep the fresh emulator awake and dismiss its insecure test lock.
adb shell settings put system screen_off_timeout 2147483647
adb shell settings put secure anr_show_background 0
adb shell locksettings set-disabled true
adb shell wm size 1080x1920
adb shell wm density 360
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell input keyevent KEYCODE_MENU
adb install app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -W -n com.wordrecall.app/.MainActivity | tee "$tmp/launch.txt"
grep -q "^Status: ok" "$tmp/launch.txt"
ui_ok=0
for ((attempt=1; attempt<=8; attempt++)); do
  # Fresh AOSP Launcher3 occasionally hangs during the initial graphics setup.
  # Clear only that known emulator dialog, never a dialog from the app under test.
  focus="$(timeout 8 adb shell dumpsys window | grep -m1 'mCurrentFocus' || true)"
  if [[ "$focus" == *"Application Not Responding: com.android.launcher3"* ]]; then
    echo "Recovering from emulator Launcher3 background ANR before inspecting the study screen."
    adb shell am force-stop com.android.launcher3
    adb shell input keyevent KEYCODE_BACK
    adb shell am start -W -n com.wordrecall.app/.MainActivity
    sleep 2
  fi
  adb shell rm -f /sdcard/wordrecall-ui.xml
  if timeout 15 adb shell uiautomator dump /sdcard/wordrecall-ui.xml &&
     timeout 8 adb pull /sdcard/wordrecall-ui.xml "$tmp/screen.xml" >/dev/null &&
     python3 - "$tmp/screen.xml" <<'PY2'
import sys
from xml.etree import ElementTree
nodes = list(ElementTree.parse(sys.argv[1]).iter("node"))
words = {node.attrib.get("text") for node in nodes if node.attrib.get("package") == "com.wordrecall.app"}
required = {"开始学习", "收藏", "内容", "设置", "本次学习"}
packages = {node.attrib.get("package") for node in nodes}
assert required <= words, f"Missing expected UI labels: {required - words}; UI packages: {packages}"
PY2
  then
    ui_ok=1
    break
  fi
  sleep 3
done
test "$ui_ok" = 1
adb logcat -d -b crash > "$tmp/crash.log"
if grep -q "Process: com.wordrecall.app" "$tmp/crash.log"; then cat "$tmp/crash.log" >&2; exit 1; fi
echo "Passed: clean install and visible Chinese study UI while Wi-Fi and cellular data were disabled."

if [[ -n "${WORDRECALL_FIXTURE_APK:-}" ]]; then
   bash tools/android_screenoff_smoke.sh "$WORDRECALL_FIXTURE_APK"
fi
