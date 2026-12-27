#!/bin/bash
# Runs the on-device tests, then collects the screenshots they took.
mkdir -p shots
adb shell settings put global hide_error_dialogs 1
adb logcat -c
./gradlew :app:connectedDebugAndroidTest; code=$?
adb pull /sdcard/Download/. shots/ || true
adb logcat -d -v time > shots/logcat.txt
exit $code
