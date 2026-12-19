#!/bin/bash
# Pull the newest session folder from the phone into data/sessions/<name>/.
# Usage: tools/pull.sh
# Never overwrites: an existing folder gets a _2, _3, ... suffix.
# Pulls into a temporary folder first, then moves it into place.
# Prints file sizes, the imu.csv line count and the measured IMU sample rate.
#
# imu.csv layout (core/.../SessionCsv.kt): header "type,tNanos,axG,...", rows start with
# "imu" and the nanosecond timestamp is column 2 (awk $2). Vision rows are "vision".

ADB="${ADB:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}"
ROOT="${IMU_ROOT:-$(cd "$(dirname "$0")/.." && pwd)}"
REMOTE_BASE="/storage/emulated/0/Android/data/com.imu.pullup/files/sessions"
DEST_BASE="$ROOT/data/sessions"

fail() { echo "FAIL: $*"; exit 1; }

[ -x "$ADB" ] || fail "adb not found at $ADB"
ndev=$("$ADB" devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
[ "$ndev" -eq 0 ] && fail "no phone in 'adb devices'"
[ "$ndev" -gt 1 ] && [ -z "${ANDROID_SERIAL:-}" ] && fail "$ndev devices connected; set ANDROID_SERIAL to choose one"

listing=$("$ADB" shell ls "$REMOTE_BASE" 2>&1 | tr -d '\r') || fail "cannot list $REMOTE_BASE"
newest=$(printf '%s\n' "$listing" | grep -E '^[0-9]{8}_[0-9]{6}' | sort | tail -1)
[ -n "$newest" ] || fail "no session folders under $REMOTE_BASE (adb said: $listing)"

mkdir -p "$DEST_BASE" || fail "cannot create $DEST_BASE"
final="$DEST_BASE/$newest"
i=2
while [ -e "$final" ]; do final="$DEST_BASE/${newest}_$i"; i=$((i + 1)); done

tmp="$DEST_BASE/.incoming_$$"
mkdir "$tmp" || fail "cannot create $tmp"
echo "Pulling $REMOTE_BASE/$newest -> $final"
"$ADB" pull "$REMOTE_BASE/$newest" "$tmp/" || { rm -rf "$tmp"; fail "adb pull failed"; }
if [ ! -d "$tmp/$newest" ]; then rm -rf "$tmp"; fail "pull produced no folder"; fi
mv -n "$tmp/$newest" "$final" || { rm -rf "$tmp"; fail "could not move into $final"; }
rm -rf "$tmp"

echo "--- files ---"
ls -lh "$final" | tail -n +2

if [ -f "$final/imu.csv" ]; then
  echo "imu.csv line count (incl. header): $(wc -l < "$final/imu.csv" | tr -d ' ')"
  awk -F, 'NR > 1 && $1 == "imu" {
             n++; t = $2 + 0
             if (n == 1 || t < mn) mn = t
             if (n == 1 || t > mx) mx = t
           }
           END {
             if (n < 2 || mx <= mn) printf "measured imu rate: n/a (%d imu rows)\n", n
             else printf "measured imu rate: %.2f Hz (%d imu rows over %.2f s)\n", (n - 1) / ((mx - mn) / 1e9), n, (mx - mn) / 1e9
           }' "$final/imu.csv"
else
  echo "WARN: no imu.csv in pulled folder"
fi

echo "PASS pulled: $final"
