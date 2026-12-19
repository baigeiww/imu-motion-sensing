#!/usr/bin/env python3
"""Find impact-like events (peaks of acceleration jerk) in imu.csv and imu_s2.csv of one session and pair them.

Gentle racket-on-racket taps (1-5 g) are below the sync-tap threshold of imu_events.py, so this uses the
sample-to-sample change of the acceleration vector. Prints the s2-s1 arrival-time difference per pair.
It is an ARRIVAL-time difference: BLE batching adds 30-40 ms of jitter, so one pair proves nothing; use several.
Usage: imu_pairs.py session_dir [--min-jerk 1.2] [--window-ms 120]
"""
import argparse, csv, sys
import numpy as np


def load(path):
    rows = [r for r in csv.DictReader(open(path)) if r["type"] == "imu"]
    t = np.array([int(r["tNanos"]) for r in rows]) / 1e9
    a = np.array([[float(r[k]) for k in ("axG", "ayG", "azG")] for r in rows])
    return t, a


def events(t, a, min_jerk, merge=0.08):
    j = np.r_[0, np.linalg.norm(np.diff(a, axis=0), axis=1)]
    out = []
    for i in range(1, len(j) - 1):
        if j[i] >= min_jerk and j[i] >= j[i - 1] and j[i] >= j[i + 1]:
            if out and t[i] - out[-1][0] < merge:
                if j[i] > out[-1][1]:
                    out[-1] = (t[i], j[i])
            else:
                out.append((t[i], j[i]))
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("session_dir")
    ap.add_argument("--min-jerk", type=float, default=1.2)
    ap.add_argument("--window-ms", type=float, default=120)
    a = ap.parse_args()
    try:
        t1, a1 = load(a.session_dir + "/imu.csv")
        t2, a2 = load(a.session_dir + "/imu_s2.csv")
    except OSError as e:
        sys.exit("cannot read session files: %s" % e)
    e1, e2 = events(t1, a1, a.min_jerk), events(t2, a2, a.min_jerk)
    t0 = t1[0]
    print("s1 %d events, s2 %d events" % (len(e1), len(e2)))
    diffs = []
    for x, jx in e1:
        for y, jy in e2:
            if abs(y - x) * 1e3 < a.window_ms:
                diffs.append((y - x) * 1e3)
                print("t=%.2fs  s2-s1=%+.0f ms  jerk %.1f / %.1f g" % (x - t0, (y - x) * 1e3, jx, jy))
    if diffs:
        print("pairs %d, median %+.0f ms" % (len(diffs), float(np.median(diffs))))


if __name__ == "__main__":
    main()
