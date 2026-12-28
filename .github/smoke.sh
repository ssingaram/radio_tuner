#!/bin/bash
# Installs the finished APK, opens it, presses play, and fails on any crash.
set -e
mkdir -p shots
# Play Protect in Singapore blocks sideloaded apps that declare any of these.
AAPT=$(ls -d "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)
"$AAPT" dump xmltree --file AndroidManifest.xml RadioTuner-*.apk > shots/manifest.txt
grep -q 'ssingaram' shots/manifest.txt
if grep -E 'READ_SMS|RECEIVE_SMS|NOTIFICATION_LISTENER|BIND_ACCESSIBILITY' shots/manifest.txt; then echo "::error::Play Protect would block this"; exit 1; fi
adb install RadioTuner-*.apk
adb shell pm grant com.ssingaram.radiotuner android.permission.POST_NOTIFICATIONS
adb logcat -c
adb shell am start -W -n com.ssingaram.radiotuner/.ui.MainActivity
sleep 12
adb shell input keyevent KEYCODE_MEDIA_PLAY
adb shell uiautomator dump /sdcard/ui.xml >/dev/null || true
XY=$(adb shell cat /sdcard/ui.xml | grep -o 'content-desc="Play"[^>]*bounds="[^"]*"' | head -1 | grep -oE '[0-9]+' | tail -4 | xargs || true)
if [ -n "$XY" ]; then set -- $XY; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); fi
sleep 15
adb exec-out screencap -p > shots/release.png
adb logcat -d -v time > shots/release-logcat.txt
adb shell pidof com.ssingaram.radiotuner
! grep -A20 "FATAL EXCEPTION" shots/release-logcat.txt
