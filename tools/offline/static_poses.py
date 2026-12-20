"""List the still segments of a session and the mean acceleration (g) in each, per sensor.

Use for the axis calibration: put the racket in a pose, keep it still >= 4 s, next pose, ...
Usage: static_poses.py SESSION_DIR [--min-sec 4] [--gyro-dps 8]
Reads imu_retimed_raw_<n>.csv if present (run imu_retime_raw.py first), else imu.csv / imu_s2.csv.
Prints for each still segment: start-end (s since first sample), mean ax,ay,az, |a|, and the dominant axis with sign.
"""
import argparse, csv, os
import numpy as np


def load(session, slot):
    p = os.path.join(session, f"imu_retimed_raw_{slot}.csv")
    if os.path.exists(p):
        rows = list(csv.DictReader(open(p)))
        t = np.array([int(r["retimedNs"]) for r in rows]) / 1e9
        cols = ("axG", "ayG", "azG", "gxDps", "gyDps", "gzDps")
    else:
        p = os.path.join(session, "imu.csv" if slot == 1 else "imu_s2.csv")
        rows = [r for r in csv.DictReader(open(p)) if r.get("type", "imu") == "imu"]
        t = np.array([int(r["tNanos"]) for r in rows]) / 1e9
        cols = ("axG", "ayG", "azG", "gxDps", "gyDps", "gzDps")
    d = np.array([[float(r[c]) for c in cols] for r in rows])
    return t - t[0], d[:, :3], d[:, 3:]


def still_segments(t, acc, gyr, min_sec, gyro_dps):
    g = np.linalg.norm(gyr, axis=1)
    # smooth over ~0.2 s; "still" = low rotation and acceleration magnitude steady near 1 g
    k = 20
    gs = np.convolve(g, np.ones(k) / k, "same")
    a = np.linalg.norm(acc, axis=1)
    as_ = np.sqrt(np.convolve((a - 1) ** 2, np.ones(k) / k, "same"))
    still = (gs < gyro_dps) & (as_ < 0.05)
    segs, i, n = [], 0, len(t)
    while i < n:
        if still[i]:
            j = i
            while j + 1 < n and still[j + 1]:
                j += 1
            if t[j] - t[i] >= min_sec:
                segs.append((i, j))
            i = j + 1
        else:
            i += 1
    return segs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("session"); ap.add_argument("--min-sec", type=float, default=4.0)
    ap.add_argument("--gyro-dps", type=float, default=8.0)
    a = ap.parse_args()
    for slot in (1, 2):
        try:
            t, acc, gyr = load(a.session, slot)
        except FileNotFoundError:
            continue
        print(f"== s{slot}: {len(t)} samples, {t[-1]:.1f} s")
        for i, j in still_segments(t, acc, gyr, a.min_sec, a.gyro_dps):
            m = acc[i + 20:j - 20].mean(axis=0) if j - i > 60 else acc[i:j + 1].mean(axis=0)
            ax = int(np.argmax(np.abs(m)))
            print(f"  {t[i]:6.1f}-{t[j]:6.1f} s  mean g = ({m[0]:+.3f}, {m[1]:+.3f}, {m[2]:+.3f})  |a|={np.linalg.norm(m):.3f}  dominant {'+-'[int(m[ax] < 0)]}{'XYZ'[ax]}")


if __name__ == "__main__":
    main()
