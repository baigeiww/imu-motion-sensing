#!/bin/bash
# Screenshot the phone screen into docs/shots/<name>.png and print the absolute path.
# Usage: tools/shot.sh [name]     (name defaults to a timestamp; never overwrites)

ADB="${ADB:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}"
ROOT="${IMU_ROOT:-$(cd "$(dirname "$0")/.." && pwd)}"
OUT="$ROOT/docs/shots"

fail() { echo "FAIL: $*"; exit 1; }

[ -x "$ADB" ] || fail "adb not found at $ADB"
ndev=$("$ADB" devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
[ "$ndev" -eq 0 ] && fail "no phone in 'adb devices'"
[ "$ndev" -gt 1 ] && [ -z "${ANDROID_SERIAL:-}" ] && fail "$ndev devices connected; set ANDROID_SERIAL to choose one"

name="${1:-$(date +%Y%m%d_%H%M%S)}"
name="${name%.png}"
name=$(printf '%s' "$name" | tr '/ ' '__')

mkdir -p "$OUT" || fail "cannot create $OUT"
dest="$OUT/$name.png"
i=2
while [ -e "$dest" ]; do dest="$OUT/${name}_$i.png"; i=$((i + 1)); done

tmp="$dest.part"
"$ADB" exec-out screencap -p > "$tmp" 2>/dev/null || { rm -f "$tmp"; fail "screencap failed"; }
sig=$(head -c 4 "$tmp" | od -An -tx1 | tr -d ' \n')
if [ ! -s "$tmp" ] || [ "$sig" != "89504e47" ]; then
  rm -f "$tmp"
  fail "output is not a PNG (phone locked or adb error)"
fi
mv -n "$tmp" "$dest"
echo "$dest"
