#!/usr/bin/env bash
# Installs Juice on the running emulator, grants what a person would grant by hand, then runs the capture script.
set -x
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell appops set com.juice SYSTEM_ALERT_WINDOW allow
adb shell pm grant com.juice android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +com.juice
adb shell settings put global window_animation_scale 1
mkdir -p promo-out
cd tools/promo && PROMO_OUT="$GITHUB_WORKSPACE/promo-out" python3 "${PROMO_SCRIPT:-explore.py}" 2>&1 | tee "$GITHUB_WORKSPACE/promo-out/log.txt"
true
