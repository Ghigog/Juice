#!/usr/bin/env bash
# Installs Juice on the running emulator, grants what a person would grant by hand, seeds a player
# part-way through the game (level 10, juice near full), then runs the capture script.
set -x
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell appops set com.juice SYSTEM_ALERT_WINDOW allow
adb shell pm grant com.juice android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +com.juice
# A busy software-rendered emulator makes the launcher ANR; keep those dialogs off the footage.
adb shell settings put global hide_error_dialogs 1
now=$(($(adb shell date +%s | tr -d '\r') * 1000))
cat > /tmp/economy.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="categories">{&quot;main&quot;:{&quot;juice&quot;:9900,&quot;meter&quot;:80.0}}</string>
    <long name="savedAt" value="$now" />
</map>
XML
adb push /tmp/economy.xml /data/local/tmp/economy.xml
adb shell run-as com.juice mkdir -p shared_prefs
adb shell run-as com.juice cp /data/local/tmp/economy.xml shared_prefs/economy.xml
adb shell run-as com.juice ls -la shared_prefs
mkdir -p promo-out
python3 tools/promo/fake_groq.py > promo-out/fake_groq.txt 2>&1 &
cd tools/promo && PROMO_OUT="$GITHUB_WORKSPACE/promo-out" python3 "${PROMO_SCRIPT:-coach.py}" 2>&1 | tee "$GITHUB_WORKSPACE/promo-out/log.txt"
true
