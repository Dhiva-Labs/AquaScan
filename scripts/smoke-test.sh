#!/usr/bin/env bash
# Emulator smoke test: install, launch, walk to the camera, check for crashes.
set -u
APK_DIR=${1:-apk}
PKG=com.dhivalabs.aquascan
mkdir -p smoke
adb install -r -g "$(ls "$APK_DIR"/*.apk | head -1)"
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 6
# FLAG_SECURE blocks screenshots in the app; screencap shows black, so the
# check relies on the process and the log instead.
adb exec-out screencap -p > smoke/library.png || true
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml smoke/library.xml >/dev/null || true
# Cloud build: open the Google Drive dialog once and close it.
if grep -q 'text="Drive"' smoke/library.xml 2>/dev/null; then
  B=$(grep -o 'text="Drive"[^>]*bounds="[^"]*"' smoke/library.xml | grep -o 'bounds="[^"]*"' | head -1 | tr -dc '0-9,[]')
  DX=$(echo "$B" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\1 \3/' | awk '{print int(($1+$2)/2)}')
  DY=$(echo "$B" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\2 \4/' | awk '{print int(($1+$2)/2)}')
  adb shell input tap "$DX" "$DY"
  sleep 2
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml smoke/drive.xml >/dev/null || true
  if grep -q 'Google Drive' smoke/drive.xml 2>/dev/null; then echo "Drive dialog opened"; else echo "Drive dialog did not open"; fi
  adb shell input keyevent KEYCODE_BACK
  sleep 1
fi
# Tap "Scan" (permission is pre-granted by install -g) and let the camera run.
if grep -q 'text="Scan"' smoke/library.xml 2>/dev/null; then
  BOUNDS=$(grep -o 'text="Scan"[^>]*bounds="[^"]*"' smoke/library.xml | grep -o 'bounds="[^"]*"' | head -1 | tr -dc '0-9,[]' )
  X=$(echo "$BOUNDS" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\1 \3/' | awk '{print int(($1+$2)/2)}')
  Y=$(echo "$BOUNDS" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\2 \4/' | awk '{print int(($1+$2)/2)}')
  adb shell input tap "$X" "$Y"
  sleep 8
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml smoke/camera.xml >/dev/null || true
  # Capture a photo with the emulator's virtual camera, then open the review.
  if grep -q 'text="Capture"' smoke/camera.xml 2>/dev/null; then
    B=$(grep -o 'text="Capture"[^>]*bounds="[^"]*"' smoke/camera.xml | grep -o 'bounds="[^"]*"' | head -1 | tr -dc '0-9,[]')
    CX=$(echo "$B" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\1 \3/' | awk '{print int(($1+$2)/2)}')
    CY=$(echo "$B" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\2 \4/' | awk '{print int(($1+$2)/2)}')
    adb shell input tap "$CX" "$CY"
    sleep 6
  fi
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml smoke/after-capture.xml >/dev/null || true
else
  echo "Scan button not found on the first screen"
fi
adb logcat -d > smoke/logcat.txt
if ! adb shell pidof $PKG >/dev/null; then
  echo "App is not running"; grep -E "FATAL|AndroidRuntime" -A20 smoke/logcat.txt | head -60; exit 1
fi
if grep -E "FATAL EXCEPTION|UnsatisfiedLinkError|SIGSEGV|SIGABRT" smoke/logcat.txt | grep -i -E "aquascan|$PKG|libaquascan" ; then
  echo "Crash found in log"; grep -E "FATAL|AndroidRuntime|DEBUG" -A20 smoke/logcat.txt | head -80; exit 1
fi
echo "Smoke test passed"
