#!/usr/bin/env bash
# Opens each screen of a debug build over the demo vault on an emulator and saves a screenshot.
# Usage: screens.sh <debug.apk> <out dir>
set -u
A="$ANDROID_HOME/platform-tools/adb"
APK="$1"; OUT="$2"
mkdir -p "$OUT"
"$A" install -r "$APK"
for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$A" shell settings put global "$k" 0; done
"$A" shell svc power stayon true
"$A" shell wm dismiss-keyguard || true
"$A" shell input keyevent 82 || true
"$A" logcat -c

shot() {
  "$A" shell am start -n com.theprobyte.vault/.MainActivity --es shot "$1" > /dev/null
  sleep "${2:-4}"
  "$A" exec-out screencap -p > "$OUT/$1.png"
  echo "shot $1"
}

"$A" shell am start -n com.theprobyte.vault/.MainActivity > /dev/null
sleep 6
for s in create unlock unlock_password list list_ring search select detail editor generator settings settings_security backup health folders chrome trash; do
  shot "$s"
done
for s in ${EXTRA_SHOTS:-}; do shot "$s"; done

# Any crash in Vault, for reading without a phone.
"$A" logcat -d | grep -B2 -A40 "FATAL EXCEPTION" > "$OUT/crashes.txt" || true
"$A" logcat -d -s AndroidRuntime:E > "$OUT/runtime.txt" || true
ls -la "$OUT"
