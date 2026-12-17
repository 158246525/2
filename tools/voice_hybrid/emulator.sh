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
api_level="${WORDRECALL_API_LEVEL:-35}"
case "$api_level" in 35|36|37) ;; *) exit 1 ;; esac
sdk_api="${WORDRECALL_SDK_API:-$api_level}"
image_variant="${WORDRECALL_IMAGE_VARIANT:-default}"
image_abi="${WORDRECALL_IMAGE_ABI:-x86_64}"
case "$api_level:$sdk_api:$image_variant:$image_abi" in
  35:35:default:x86_64|36:36:default:x86_64|37:37.0:default:x86_64|37:37.0:google_apis:x86_64) ;;
  *) echo "Unsupported emulator test image: $api_level:$image_variant:$image_abi" >&2; exit 1 ;;
esac
avd="wordrecall_hybrid_api${api_level}_${image_variant}"
partition_mib=3072
memory_mib=2048
if [[ "$api_level" == 37 ]]; then memory_mib=4096; fi
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export ANDROID_AVD_HOME="$tmp/avd"
mkdir -p "$ANDROID_AVD_HOME"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK location missing}}"
emulator="$sdk/emulator/emulator"
test -x "$emulator"
printf "no\n" | avdmanager create avd --force --name "$avd" --path "$ANDROID_AVD_HOME/$avd.avd" --package "system-images;android-${sdk_api};${image_variant};${image_abi}"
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
"$emulator" -avd "$avd" -partition-size "$partition_mib" -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory "$memory_mib" > "$tmp/emulator.log" 2>&1 &
emu=$!
cleanup() {
  local status=$?
  trap - EXIT
  if [[ "$status" -ne 0 ]]; then
    tail -80 "$tmp/emulator.log" >&2 || true
    timeout 10 adb shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mShowingLockscreen' >&2 || true
    timeout 15 adb logcat -d -b crash >&2 || true
    timeout 15 adb logcat -d -s 'WordRecallPlayback:D' 'WordRecallSpeech:D' 'WordRecallLetters:D' 'ExoPlayerImplInternal:W' 'AndroidRuntime:E' 'lmkd:I' 'ActivityManager:W' '*:S' >&2 || true
    timeout 10 adb shell dumpsys activity services com.wordrecall.ttshybrid >&2 || true
    timeout 10 adb shell cat /proc/meminfo | head -12 >&2 || true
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
# Prefer the observed page size rather than inferring it from the image name.
page_size="$(adb shell getconf PAGE_SIZE 2>/dev/null | tr -d '\r\n' || true)"
if [[ ! "$page_size" =~ ^[0-9]+$ ]]; then
  page_kib="$(adb shell cat /proc/self/smaps 2>/dev/null | awk '/^KernelPageSize:/ && !seen++ { print $2 }' || true)"
  if [[ "$page_kib" =~ ^[0-9]+$ ]]; then page_size="$((page_kib * 1024))"; else page_size=unavailable; fi
fi
actual_abi="$(adb shell getprop ro.product.cpu.abi | tr -d '\r\n')"
[[ "$actual_abi" == "$image_abi" ]] || { echo "Unexpected runtime ABI: $actual_abi" >&2; exit 1; }
actual_api="$(adb shell getprop ro.build.version.sdk | tr -d '\r\n')"
[[ "$actual_api" == "$api_level" ]] || { echo "Unexpected runtime API: $actual_api" >&2; exit 1; }
echo "Android API $actual_api ($sdk_api image), $image_variant ($actual_abi), observed page size $page_size."
# Fresh AOSP images still start framework services asynchronously after boot_completed.
adb shell settings put secure anr_show_background 0
if [[ "$api_level" == 37 ]]; then
  timeout 15 adb shell am wait-for-broadcast-idle || echo "Broadcast queue not yet idle; UI assertions remain mandatory."
fi
# Keep all user-flow checks offline, including the 35 and 36 AOSP legs.
adb shell cmd connectivity airplane-mode enable
test "$(adb shell settings get global airplane_mode_on | tr -d '\r\n')" = 1
adb shell svc wifi disable
adb shell svc data disable
wifi_state=""
for ((attempt=0; attempt<8; attempt++)); do
  wifi_state="$(adb shell settings get global wifi_on | tr -d '\r\n')"
  [[ "$wifi_state" == 0 ]] && break
  sleep 1
done
[[ "$wifi_state" == 0 ]] || { echo "Wi-Fi remained enabled during offline fixture setup: $wifi_state" >&2; exit 1; }
# Device-only setup: keep the fresh emulator awake and dismiss its insecure test lock.
adb shell settings put system screen_off_timeout 2147483647
adb shell locksettings set-disabled true
adb shell wm size 1080x1920
adb shell wm density 360
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell input keyevent KEYCODE_MENU
proof="${1:?Bundled synthetic candidate APK}"
adb install "$proof"
adb shell am force-stop com.android.launcher3
# Measure the fresh start independently of later long-running playback checks.
if [[ "$api_level:$image_variant" == 35:default ]]; then
  bash tools/voice_hybrid/measure_compact_start.sh
  adb shell pm clear com.wordrecall.ttshybrid | grep -q Success
fi
bash tools/voice_hybrid/screenoff.sh
bash tools/voice_hybrid/essay_smoke.sh
bash tools/voice_hybrid/daily_card_smoke.sh
