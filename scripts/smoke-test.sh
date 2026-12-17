#!/usr/bin/env bash
# Emulator smoke test: install, launch, visit settings, walk to the camera,
# take a photo, open the review and fail on any crash.
set -u
APK_DIR=${1:-apk}
PKG=${2:-com.dhivalabs.aquascan}
rm -rf smoke/*.xml; mkdir -p smoke

# dump NAME: saves the current UI tree as smoke/NAME.xml
dump() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "smoke/$1.xml" >/dev/null || true
}

# tap FILE LABEL: taps the first node whose text or content-desc is LABEL.
tap() {
  local b
  b=$(grep -o -E "(text|content-desc)=\"$2\"[^>]*bounds=\"[^\"]*\"" "smoke/$1.xml" 2>/dev/null | grep -o 'bounds="[^"]*"' | head -1 | tr -dc '0-9,[]')
  if [ -z "$b" ]; then echo "\"$2\" not found on $1"; return 1; fi
  local x y
  x=$(echo "$b" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\1 \3/' | awk '{print int(($1+$2)/2)}')
  y=$(echo "$b" | sed -E 's/\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]/\2 \4/' | awk '{print int(($1+$2)/2)}')
  adb shell input tap "$x" "$y"
}

adb install -r -g "$(ls "$APK_DIR"/*.apk | head -1)"
adb logcat -c
adb shell am start -W -n $PKG/com.dhivalabs.aquascan.MainActivity
sleep 6
# FLAG_SECURE blocks screenshots in the app, so the checks rely on the UI
# tree, the process and the log.
dump library

# Cloud build: open the Google Drive dialog once and close it.
if tap library "Drive"; then
  sleep 2; dump drive
  if grep -q 'Google Drive' smoke/drive.xml 2>/dev/null; then echo "Drive dialog opened"; else echo "Drive dialog did not open"; fi
  adb shell input keyevent KEYCODE_BACK
  sleep 1
fi

# Settings: open, flip the theme to dark and back, return.
if tap library "Settings"; then
  sleep 3; dump settings
  tap settings "Dark" && sleep 2 && tap settings "System" && sleep 1
  adb shell input keyevent KEYCODE_BACK
  sleep 2; dump library
fi

# Scan (permission is pre-granted by install -g), take a photo with the
# emulator's virtual camera, then open the review.
if tap library "Scan"; then
  sleep 8; dump camera
  if tap camera "Capture"; then
    sleep 6; dump after-capture
    tap after-capture "Done \(1\)" && sleep 5 && dump review
  fi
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
for f in settings review; do [ -f smoke/$f.xml ] && echo "Reached $f screen"; done
echo "Smoke test passed"
