#!/bin/bash
# Install the debug APK on the connected phone, grant runtime permissions,
# launch the app and print its pid (or FAIL).
# Usage: tools/install.sh
# The phone may show an install confirmation dialog: the user must accept it on the phone.
# Set ANDROID_SERIAL=<serial> if more than one device is connected.

ADB="${ADB:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}"
ROOT="${IMU_ROOT:-$(cd "$(dirname "$0")/.." && pwd)}"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
PKG="com.imu.pullup"
ACT="$PKG/.MainActivity"

fail() { echo "FAIL: $*"; exit 1; }

pid_of() {
  local p
  p=$("$ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
  if [ -z "$p" ]; then
    p=$("$ADB" shell ps -A 2>/dev/null | tr -d '\r' | awk -v pkg="$PKG" '$NF == pkg {print $2; exit}')
  fi
  echo "$p"
}

[ -x "$ADB" ] || fail "adb not found at $ADB"
[ -f "$APK" ] || fail "APK missing: $APK (the main session must build it first)"

ndev=$("$ADB" devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
[ "$ndev" -eq 0 ] && fail "no phone in 'adb devices' (plug in, enable USB debugging, accept the RSA prompt)"
[ "$ndev" -gt 1 ] && [ -z "${ANDROID_SERIAL:-}" ] && fail "$ndev devices connected; set ANDROID_SERIAL to choose one"

echo "Installing $APK"
echo "NOTE: if the phone shows an install confirmation, the user must accept it on the phone."
out=$("$ADB" install -r "$APK" 2>&1 | tr -d '\r')
echo "$out" | tail -3
echo "$out" | grep -q "Success" || fail "adb install did not report Success"

for p in android.permission.CAMERA android.permission.BLUETOOTH_SCAN \
         android.permission.BLUETOOTH_CONNECT android.permission.POST_NOTIFICATIONS \
         android.permission.RECORD_AUDIO; do
  r=$("$ADB" shell pm grant "$PKG" "$p" 2>&1 | tr -d '\r')
  if [ -z "$r" ]; then echo "granted $p"; else echo "WARN grant $p: $r"; fi
done

r=$("$ADB" shell am start -n "$ACT" 2>&1 | tr -d '\r')
echo "$r" | tail -3
echo "$r" | grep -q "Error" && fail "am start failed"

echo "waiting 6 s for the app to start ..."
sleep 6
pid=$(pid_of)
if [ -z "$pid" ]; then
  fail "app not running after launch (crash?). Run tools/logs.sh"
fi
echo "PASS pid=$pid"
