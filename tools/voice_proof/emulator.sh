#!/usr/bin/env bash
# Exercise bundled synthetic speech on Android without any device network.
set -euo pipefail
if [[ ! -c /dev/kvm ]]; then
  echo "This CI host has no KVM; offline startup test did not run." >&2
  exit 1
fi
if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then
  sudo setfacl -m "u:$(id -un):rw" /dev/kvm
fi
avd=wordrecall_api35
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export ANDROID_AVD_HOME="$tmp/avd"
mkdir -p "$ANDROID_AVD_HOME"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK location missing}}"
emulator="$sdk/emulator/emulator"
test -x "$emulator"
printf "no\n" | avdmanager create avd --force --name "$avd" --path "$ANDROID_AVD_HOME/$avd.avd" --package "system-images;android-35;default;x86_64"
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
printf '\ndisk.dataPartition.size=3072M\n' >> "$avd_config"
df -h "$ANDROID_AVD_HOME"
"$emulator" -avd "$avd" -partition-size 3072 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 2048 > "$tmp/emulator.log" 2>&1 &
emu=$!
cleanup() {
  if [[ "$?" -ne 0 ]]; then
    tail -80 "$tmp/emulator.log" >&2 || true
    timeout 10 adb shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mShowingLockscreen' >&2 || true
    timeout 15 adb logcat -d -b crash >&2 || true
  fi
  kill "$emu" 2>/dev/null || true
  rm -rf "$tmp"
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
proof="${1:?Bundled speech test-only APK}"
adb install "$proof"
adb logcat -c
adb shell am start -W -n com.wordrecall.ttsproof/com.wordrecall.app.ModelProofActivity
for attempt in $(seq 1 35); do
  adb logcat -d -s 'WordRecallModelProof:I' '*:S' > "$tmp/model.log"
  if grep -q 'FAIL' "$tmp/model.log"; then cat "$tmp/model.log"; exit 1; fi
  if grep -q 'PASS voice=us' "$tmp/model.log" && grep -q 'PASS voice=uk' "$tmp/model.log" && grep -q 'PASS voice=zh' "$tmp/model.log"; then
    cat "$tmp/model.log"
    for voice in us uk zh; do
      adb shell run-as com.wordrecall.ttsproof test -s "cache/$voice.wav"
    done
    echo "Verified three synthetic speech samples generated fully offline on Android 15 x86_64."
    exit 0
  fi
  sleep 2
done
cat "$tmp/model.log"
exit 1
