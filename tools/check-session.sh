#!/bin/bash
# Sanity-check one pulled session folder. Prints PASS/WARN lines.
# Usage: tools/check-session.sh <folder>
# Exit 0 = all PASS, 1 = at least one WARN, 2 = usage error.
#
# Rate band: the IMU must be near 100 Hz. PASS if 90..110 Hz (tolerance chosen here,
# not in Config.kt; AGENTS.md says below 80 Hz the app resends the rate command).

RATE_LO=90
RATE_HI=110
IMU_HEADER="type,tNanos,axG,ayG,azG,gxDps,gyDps,gzDps,rollDeg,pitchDeg,yawDeg,chinAboveBar,noseToBarNorm,elbowAngleDeg,shoulderTiltDeg,gripWidthRatio,confidence"

[ $# -eq 1 ] || { echo "usage: $0 <session folder>"; exit 2; }
dir="$1"
[ -d "$dir" ] || { echo "usage: no such folder: $dir"; exit 2; }

warns=0
pass() { echo "PASS  $*"; }
warn() { echo "WARN  $*"; warns=$((warns + 1)); }

# 1. Files exist and are non-empty
for f in imu.csv pose.csv video.mp4 reps.csv events.csv meta.json; do
  if [ -s "$dir/$f" ]; then
    pass "file $f present, $(wc -c < "$dir/$f" | tr -d ' ') bytes"
  else
    warn "file $f missing or empty"
  fi
done

# 2. imu.csv header, row shape, measured rate
if [ -s "$dir/imu.csv" ]; then
  if [ "$(head -1 "$dir/imu.csv" | tr -d '\r')" = "$IMU_HEADER" ]; then
    pass "imu.csv header matches SessionCsv"
  else
    warn "imu.csv header differs from SessionCsv header"
  fi
  read -r n rate bad <<EOF
$(awk -F, 'NR == 1 { next }
  { if (NF != 17) bad++ }
  $1 == "imu" {
    n++; t = $2 + 0
    if (n == 1 || t < mn) mn = t
    if (n == 1 || t > mx) mx = t
  }
  END {
    r = (n > 1 && mx > mn) ? (n - 1) / ((mx - mn) / 1e9) : 0
    printf "%d %.2f %d\n", n + 0, r, bad + 0
  }' "$dir/imu.csv")
EOF
  if [ "${bad:-0}" -eq 0 ]; then
    pass "imu.csv every data row has 17 fields"
  else
    warn "imu.csv has $bad rows that are not 17 fields"
  fi
  if awk -v r="$rate" -v lo="$RATE_LO" -v hi="$RATE_HI" 'BEGIN { exit !(r >= lo && r <= hi) }'; then
    pass "imu rate $rate Hz from $n imu rows (band $RATE_LO..$RATE_HI Hz)"
  else
    warn "imu rate $rate Hz from $n imu rows, outside $RATE_LO..$RATE_HI Hz"
  fi
fi

# 3. pose.csv header and rows
if [ -s "$dir/pose.csv" ]; then
  if head -1 "$dir/pose.csv" | grep -q '^tNanos,inferenceMs,'; then
    pass "pose.csv header ok"
  else
    warn "pose.csv header does not start with tNanos,inferenceMs"
  fi
  prows=$(($(wc -l < "$dir/pose.csv") - 1))
  if [ "$prows" -gt 0 ]; then pass "pose.csv $prows data rows"; else warn "pose.csv has no data rows"; fi
fi

# 4. meta.json keys (written by SessionController and SessionStore)
if [ -s "$dir/meta.json" ]; then
  for k in startedAtMs configOutputHz measuredHz device android clock; do
    if grep -q "\"$k\"[[:space:]]*:" "$dir/meta.json"; then
      pass "meta.json has $k"
    else
      warn "meta.json missing $k (written at session start)"
    fi
  done
  for k in durationSec repCount; do
    if grep -q "\"$k\"[[:space:]]*:" "$dir/meta.json"; then
      pass "meta.json has $k"
    else
      warn "meta.json missing $k (session not stopped normally?)"
    fi
  done
  vok=$(sed -n 's/.*"videoOk"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$dir/meta.json")
  if [ "$vok" = "true" ]; then
    pass "meta.json videoOk true"
  else
    warn "meta.json videoOk is '${vok:-missing}'"
  fi
  mhz=$(sed -n 's/.*"measuredHz"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$dir/meta.json")
  echo "INFO  meta measuredHz=${mhz:-missing} (imu.csv rate above is the check)"
fi

# 5. reps.csv rows vs meta repCount
if [ -s "$dir/reps.csv" ]; then
  rrows=$(($(wc -l < "$dir/reps.csv") - 1))
  rc=$(sed -n 's/.*"repCount"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$dir/meta.json" 2>/dev/null)
  if [ -n "$rc" ] && [ "$rc" != "$rrows" ]; then
    warn "reps.csv has $rrows rows but meta repCount is $rc"
  else
    pass "reps.csv $rrows rows${rc:+ (matches repCount)}"
  fi
fi

echo "---"
if [ "$warns" -eq 0 ]; then
  echo "RESULT: all checks PASS ($dir)"
  exit 0
fi
echo "RESULT: $warns WARN ($dir)"
exit 1
