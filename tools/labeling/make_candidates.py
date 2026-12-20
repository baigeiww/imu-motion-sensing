"""Candidate strokes for manual labelling: gyro-norm peaks per sensor (from imu_retimed_raw_<n>.csv) in video time.

Usage: make_candidates.py SESSION_DIR OUT_CSV [--min-dps 350] [--min-gap 0.8] [--skip-sec 0]
Video time = (retimedNs - meta.videoStartNanos)/1e9 - lag, lag s1=0.12 s, s2=0.06 s (estimated from clap vs audio on ONE session; unverified).
Player: s1 = left (black top), s2 = right (grey top) -- docs/sensor-assignment.json.
Calibration knocks (first part of the video) are skipped: everything before the last auto 'tap' in the first 40 % of the video.
"""
import argparse, csv, json, os
import numpy as np

LAG = {1: 0.120, 2: 0.059}
PLAYER = {1: "left", 2: "right"}


def peaks(t, g, thr, gap):
    idx = []
    i = 0
    order = np.argsort(-g)
    taken = np.zeros(len(g), bool)
    for k in order:
        if g[k] < thr: break
        if taken[k]: continue
        idx.append(k)
        lo = np.searchsorted(t, t[k] - gap); hi = np.searchsorted(t, t[k] + gap)
        taken[lo:hi] = True
    return sorted(idx)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("session"); ap.add_argument("out")
    ap.add_argument("--skip-sec", type=float, default=None, help="drop candidates before this video time (calibration knocks end); default: from auto taps");
    ap.add_argument("--min-dps", type=float, default=350.0); ap.add_argument("--min-gap", type=float, default=0.8)
    a = ap.parse_args()
    meta = json.load(open(os.path.join(a.session, "meta.json"))); t0 = int(meta["videoStartNanos"])
    dur = float(meta.get("videoDurationSec") or 0)
    taps = []
    for r in csv.DictReader(open(os.path.join(a.session, "events.csv"))):
        if r.get("type") == "tap": taps.append((int(r["tNanos"]) - t0) / 1e9)
    first = [x for x in taps if x < 40]  # knocks at the start
    skip = a.skip_sec if a.skip_sec is not None else ((max(first) + 1.5) if first else 0.0)
    rows = []
    for slot in (1, 2):
        d = list(csv.DictReader(open(os.path.join(a.session, f"imu_retimed_raw_{slot}.csv"))))
        t = (np.array([int(r["retimedNs"]) for r in d]) - t0) / 1e9 - LAG[slot]
        w = np.array([[float(r["gxDps"]), float(r["gyDps"]), float(r["gzDps"])] for r in d])
        g = np.convolve(np.linalg.norm(w, axis=1), np.ones(5) / 5, "same")
        for k in peaks(t, g, a.min_dps, a.min_gap):
            if t[k] < skip: continue
            rows.append((round(float(t[k]), 2), slot, PLAYER[slot], round(float(g[k]), 0)))
    rows.sort()
    with open(a.out, "w", newline="") as f:
        w = csv.writer(f); w.writerow(["id", "t_video_s", "sensor", "player", "peak_gyro_dps"])
        for i, r in enumerate(rows, 1): w.writerow([i, *r])
    print(a.session, "skip before %.1f s" % skip, "candidates", len(rows), "s1", sum(r[1] == 1 for r in rows), "s2", sum(r[1] == 2 for r in rows))


if __name__ == "__main__": main()
