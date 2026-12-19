#!/bin/bash
# Print the last 200 logcat lines of the app process, plus the last 200 FATAL/AndroidRuntime lines.
# Usage: tools/logs.sh
# logcat -v threadtime columns: date time PID TID level tag message (PID is field 3).
# If the app is not running, the pid is unknown and only FATAL/AndroidRuntime lines are shown.

ADB="${ADB:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}"
PKG="com.imu.pullup"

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
ndev=$("$ADB" devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
[ "$ndev" -eq 0 ] && fail "no phone in 'adb devices'"
[ "$ndev" -gt 1 ] && [ -z "${ANDROID_SERIAL:-}" ] && fail "$ndev devices connected; set ANDROID_SERIAL to choose one"

pid=$(pid_of)
dump=$("$ADB" logcat -d -v threadtime 2>/dev/null | tr -d '\r')

echo "=== app pid: ${pid:-not running} ==="
if [ -n "$pid" ]; then
  echo "--- last 200 lines for pid $pid ---"
  printf '%s\n' "$dump" | awk -v p="$pid" '$3 == p' | tail -200
else
  echo "(app not running: showing FATAL/AndroidRuntime lines only)"
fi

echo "--- FATAL / AndroidRuntime (last 200) ---"
printf '%s\n' "$dump" | grep -E 'FATAL|AndroidRuntime' | tail -200
