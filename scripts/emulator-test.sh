#!/usr/bin/env bash
# Runs on the CI emulator: instrumented UI test, then prints crash logs (artifact downloads aren't always reachable).
adb logcat -c
gradle :app:connectedDebugAndroidTest --stacktrace
rc=$?
mkdir -p shots
adb logcat -d -v time > shots/logcat.txt
adb pull /sdcard/Android/data/com.capji.netpulse/files shots >/dev/null 2>&1
adb exec-out screencap -p > shots/final.png
echo "=== FATAL ==="; grep -E "FATAL EXCEPTION" -A30 shots/logcat.txt | head -90
echo "=== APP ==="; grep -E "netpulse|capji" shots/logcat.txt | grep -vE "RuntimeInit|Am:|adb" | cut -c1-240 | tail -50
exit $rc
