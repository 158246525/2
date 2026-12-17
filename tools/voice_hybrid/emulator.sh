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
case "$api_level" in 26|31|35|36) ;; *) exit 1 ;; esac
image_variant="${WORDRECALL_IMAGE_VARIANT:-default}"
image_abi="${WORDRECALL_IMAGE_ABI:-x86_64}"
case "$api_level:$image_variant:$image_abi" in
  26:default:x86|31:default:x86_64|35:default:x86_64|36:google_apis_ps16k:x86_64) ;;
  *) echo "Unsupported emulator test image: $api_level:$image_variant:$image_abi" >&2; exit 1 ;;
esac
avd="wordrecall_hybrid_api${api_level}_${image_variant}"
partition_mib=3072
if [[ "$api_level" = 26 || "$api_level" = 31 ]]; then partition_mib=2048; fi
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export ANDROID_AVD_HOME="$tmp/avd"
mkdir -p "$ANDROID_AVD_HOME"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK location missing}}"
emulator="$sdk/emulator/emulator"
test -x "$emulator"
printf "no\n" | avdmanager create avd --force --name "$avd" --path "$ANDROID_AVD_HOME/$avd.avd" --package "system-images;android-${api_level};${image_variant};${image_abi}"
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
# getconf is not included in the Android 8 default image.
page_size="$(adb shell getconf PAGE_SIZE 2>/dev/null | tr -d '\r\n' || true)"
if [[ ! "$page_size" =~ ^[0-9]+$ ]]; then
  page_kib="$(adb shell cat /proc/self/smaps 2>/dev/null | awk '/^KernelPageSize:/ && !seen++ { print $2 }' || true)"
  if [[ "$page_kib" =~ ^[0-9]+$ ]]; then page_size="$((page_kib * 1024))"; else page_size=unavailable; fi
fi
if [[ "$image_variant" == google_apis_ps16k ]]; then
  [[ "$page_size" == 16384 ]] || { echo "Expected a 16 KiB runtime, found $page_size" >&2; exit 1; }
fi
actual_abi="$(adb shell getprop ro.product.cpu.abi | tr -d '\r\n')"
[[ "$actual_abi" == "$image_abi" ]] || { echo "Unexpected runtime ABI: $actual_abi" >&2; exit 1; }
echo "Android API $api_level, image $image_variant ($actual_abi), runtime page size $page_size bytes or unavailable."
# On the disposable Google image, use airplane mode before disabling radios.
# The API 35 16 KiB image previously died in the system Wi-Fi scoring thread.
if [[ "$image_variant" == google_apis_ps16k ]]; then
  adb shell cmd connectivity airplane-mode enable
  test "$(adb shell settings get global airplane_mode_on | tr -d '\r\n')" = 1
fi
adb shell svc wifi disable
adb shell svc data disable
# Device-only setup: keep the fresh emulator awake and dismiss its insecure test lock.
adb shell settings put system screen_off_timeout 2147483647
adb shell settings put secure anr_show_background 0
# The old fixture lacks some lock-management commands. Launch/visibility remains mandatory.
adb shell locksettings set-disabled true || [[ "$api_level" == 26 ]]
adb shell wm size 1080x1920
adb shell wm density 360
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || [[ "$api_level" == 26 ]]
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
