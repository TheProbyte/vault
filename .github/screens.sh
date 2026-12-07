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
"$A" shell settings put system screen_off_timeout 2147483647
"$A" shell settings put secure lockscreen.disabled 1 || true
"$A" shell locksettings set-disabled true || true
wake() {
  "$A" shell input keyevent KEYCODE_WAKEUP || true
  "$A" shell wm dismiss-keyguard || true
  "$A" shell input keyevent 82 || true
}
wake
"$A" logcat -c
"$A" logcat -G 16M || true

shot() {
  wake
  "$A" shell am start -n com.theprobyte.vault/.MainActivity --es shot "$1" > /dev/null
  sleep "${2:-4}"
  "$A" exec-out screencap -p > "$OUT/$1.png"
  # The emulator's own picture of its screen too (works even when the phone's screencap can't see the GPU's output).
  "$A" emu screenrecord screenshot "$PWD/$OUT/$1-emu.png" > /dev/null 2>&1 || true
  echo "shot $1"
}

"$A" shell am start -n com.theprobyte.vault/.MainActivity > /dev/null
sleep 6
for s in create unlock unlock_password list pull_mid pull_lock trash_fold dock_glass list_ring ring_hover add_ring show swipe sorted not_web search search_empty select detail reveal_mid revealed big big_step more hold glass glass_mid copied clip_pill pressed address editor ring_edit edit_glass edit_mid edit_swipe edit_at_15 edit_at_30 edit_at_60 edit_at_85 edit_sink generator generator_roll picture badge settings settings_feel settings_look wall_list wall_detail wall_settings font_retro font_thin icons_original icons_theme icons_glass icons_mono icons_duotone icons_letters icons_round settings_icons settings_security backup health site_hint folders chrome updates trash; do
  shot "$s"
done
for s in ${EXTRA_SHOTS:-}; do shot "$s"; done

# The list's rows gliding to a new sort, caught part-way: animations slowed 10 times for this one.
shot list 3
"$A" shell settings put global animator_duration_scale 10
sleep 1
shot reflow 1
"$A" shell settings put global animator_duration_scale 0

# How smooth it is: frame times while things move, at normal animation speed, so builds can be
# compared (the emulator draws in software, so the numbers mean most next to each other's).
for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$A" shell settings put global "$k" 1; done
: > "$OUT/frames.txt"
measure() {
  local name="$1"; shift
  "$A" shell log -t VaultPerf -p w "== $name" || true
  "$A" shell dumpsys gfxinfo com.theprobyte.vault reset > /dev/null
  "$@"
  sleep 1
  {
    echo "== $name"
    "$A" shell dumpsys gfxinfo com.theprobyte.vault | grep -E "Total frames rendered|Janky frames|percentile|Number Missed Vsync|Number High input latency|Number Slow UI thread|Number Slow bitmap uploads|Number Slow issue draw commands|Number Frame deadline missed" | head -12
  } >> "$OUT/frames.txt"
  # Each frame's timeline (input, animation, layout, drawing, the render thread), to see where the time goes.
  "$A" shell dumpsys gfxinfo com.theprobyte.vault framestats | sed -n '/---PROFILEDATA---/,/---PROFILEDATA---/p' | grep -v PROFILEDATA > "$OUT/framestats_$name.csv" || true
}
start() { wake; "$A" shell am start -n com.theprobyte.vault/.MainActivity --es shot "$1" > /dev/null; sleep "${2:-3}"; }
scroll_list() {
  for i in 1 2 3; do "$A" shell input swipe 540 1700 540 500 220; sleep 0.9; done
  for i in 1 2 3; do "$A" shell input swipe 540 500 540 1700 220; sleep 0.9; done
}
edit_swipes() {
  for i in 1 2; do
    "$A" shell input swipe 540 1500 540 700 300; sleep 1.6
    "$A" shell input swipe 540 800 540 1900 300; sleep 1.6
  done
}
start list 3; measure list_scroll scroll_list
measure item_open_close start motion_open 8
measure item_open_plain start motion_open_plain 8
start motion_detail 3; measure edit_swipe edit_swipes
measure ring_edit start ring_edit 5
for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$A" shell settings put global "$k" 0; done
cat "$OUT/frames.txt"

# What the phone was doing, in case the pictures come out blank.
{
  "$A" shell dumpsys power | grep -iE "wakefulness|mHoldingDisplay|Display Power" || true
  "$A" shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp|mDreamingLockscreen|isKeyguardShowing|mShowingDream" || true
  "$A" shell dumpsys SurfaceFlinger --list 2>/dev/null | head -30 || true
  "$A" shell wm size; "$A" shell wm density
} > "$OUT/diag.txt" 2>&1

# Any crash in Vault, for reading without a phone.
"$A" logcat -d | grep -B2 -A40 "FATAL EXCEPTION" > "$OUT/crashes.txt" || true
"$A" logcat -d -s AndroidRuntime:E VaultGlass:W > "$OUT/runtime.txt" || true
# Main-thread work that took 4ms or more (debug builds log it), with a line where each timing starts.
"$A" logcat -d -s VaultPerf:W > "$OUT/slow.txt" || true
ls -la "$OUT"
