"""Reconstruct IMU sample times from the RAW BLE callback log (raw_s<slot>.csv).

Model: callback b delivers m_b frames (20 bytes each, no device timestamp). Frame j of the
callback was sampled at u = R_b - (m_b-1-j)*T - L_b, R_b = callback arrival, L_b >= 0 latency.
With c_b = frames before callback b (loss-adjusted): R_b = a + T*(c_b+m_b-1) + L_b.
Lower envelope (iterated low-quantile line fit) gives a and T per loss-free segment; L is
relative to the minimum latency (absolute latency is unobservable). Loss: a jump of the
windowed minimum of the residual by ~k*T (k>=~3) means about k frames never arrived; nothing
is invented, a new segment starts. A latency-regime change can fake a loss ("suspected").
Usage: imu_retime_raw.py session_dir [--slots 1 2] [--period-ms 10]
"""
import argparse
import csv
import sys
from pathlib import Path

import numpy as np

FRAME = 20
WIN = 40          # callbacks per side for step detection
MIN_STEP_FRAMES = 2.4  # step (in frames) to count as loss (a lost callback is ~4)


def read_raw(path):
    cb, t, nf, bad = [], [], [], 0
    with open(path, newline="") as f:
        for r in csv.DictReader(f):
            nb = int(r["nBytes"])
            hx = r["hex"]
            m = nb // FRAME
            ok = m > 0 and nb % FRAME == 0 and len(hx) == nb * 2 and all(
                hx[i * 40:i * 40 + 4] == "5561" for i in range(m))
            if not ok:
                bad += 1
                if m == 0:
                    continue
            cb.append(int(r["cbId"]))
            t.append(int(r["tNanos"]))
            nf.append(m)
    return np.array(cb), np.array(t, dtype=np.int64), np.array(nf), bad


def _low_fit(x, y, iters=8, q=20):
    """Lower-envelope line y = a + s*x by iterated fit on the lowest q% residuals."""
    s, a = np.polyfit(x, y, 1)
    for _ in range(iters):
        r = y - (a + s * x)
        low = r <= np.percentile(r, q)
        if low.sum() < 10:
            break
        s, a = np.polyfit(x[low], y[low], 1)
    return a, s


def estimate_T(R, end_idx, nominal, loss_frames=None):
    x = end_idx.astype(float) + (0 if loss_frames is None else loss_frames)
    a, s = _low_fit(x, R - R[0])
    return s if abs(s / nominal - 1) < 0.03 else nominal


def detect_steps(R, end_idx, T, win=WIN):
    """Return list of (cb_index, lost_frames) where the windowed-min residual jumps up."""
    n = len(R)
    if n < 2 * win + 2:
        return []
    r = (R - R[0]).astype(float) - T * end_idx
    # prefix mins are costly; windows are small, so brute force with sliding views
    diff = np.zeros(n)
    for b in range(win, n - win + 1):
        diff[b] = r[b:b + win].min() - r[b - win:b].min()
    thr = MIN_STEP_FRAMES * T
    steps, b = [], win
    while b < n - win + 1:
        if diff[b] > thr:
            e = b
            while e < n - win + 1 and diff[e] > thr:
                e += 1
            seg = diff[b:e]
            # step starts at first index of the plateau; size = median of plateau top
            size = float(np.median(seg))
            steps.append((b, int(round(size / T)), size))
            b = e + win  # skip a window: the plateau of this step is not a new step
        else:
            b += 1
    return [(b, k) for b, k, _ in steps if k >= 1]


def retime(R, nf, nominal_ns=1e7):
    """Core. R: arrival ns (int64), nf: frames per callback. Returns dict of results."""
    n = len(R)
    Rf = R.astype(np.float64)
    end_idx0 = np.cumsum(nf) - 1  # frame index of last frame, no loss adjustment
    T = estimate_T(Rf, end_idx0, nominal_ns)
    steps = []
    for _ in range(3):  # refine T <-> steps
        steps = detect_steps(Rf, end_idx0.astype(float), T)
        lost = np.zeros(n)
        for b, k in steps:
            lost[b:] += k
        end_idx = end_idx0 + lost
        bounds = [0] + [b for b, _ in steps] + [n]
        slopes, weights = [], []
        for s in range(len(bounds) - 1):
            lo, hi = bounds[s], bounds[s + 1]
            if hi - lo >= 300:
                _, sl = _low_fit(end_idx[lo:hi], Rf[lo:hi] - Rf[0])
                if abs(sl / nominal_ns - 1) < 0.03:
                    slopes.append(sl)
                    weights.append(hi - lo)
        Tn = float(np.average(slopes, weights=weights)) if slopes else T
        if abs(Tn - T) < 1.0:
            T = Tn
            break
        T = Tn
    steps = detect_steps(Rf, end_idx0.astype(float), T)
    lost = np.zeros(n)
    for b, k in steps:
        lost[b:] += k
    end_idx = end_idx0 + lost
    bounds = [0] + [b for b, _ in steps] + [n]
    seg_id = np.zeros(n, dtype=int)
    Lms = np.zeros(n)
    a_s = np.zeros(n)
    T_s = np.zeros(n)
    for s in range(len(bounds) - 1):
        lo, hi = bounds[s], bounds[s + 1]
        seg_id[lo:hi] = s
        x = end_idx[lo:hi]
        Ts = T
        if hi - lo >= 300:
            _, sl = _low_fit(x, Rf[lo:hi] - Rf[0])
            if abs(sl / nominal_ns - 1) < 0.03:
                Ts = sl
        res = Rf[lo:hi] - Ts * x
        a = res.min()  # latency >= 0 relative to the minimum
        Lms[lo:hi] = (res - a) / 1e6
        a_s[lo:hi] = a
        T_s[lo:hi] = Ts
    # per-frame output
    rows = []
    for b in range(n):
        m = int(nf[b])
        last = end_idx[b]
        for j in range(m):
            idx = last - (m - 1 - j)
            u = a_s[b] + T_s[b] * idx
            rows.append((len(rows), b, j, int(R[b]), int(round(u)), Lms[b], int(seg_id[b])))
    return {"T_ns": T, "steps": steps, "lost_frames": int(lost[-1]) if n else 0,
            "segments": len(bounds) - 1, "L_ms": Lms, "seg_id": seg_id, "frames": rows,
            "bounds": bounds}


def read_parsed(path):
    vals, t = [], []
    with open(path, newline="") as f:
        rd = csv.DictReader(f)
        cols = [c for c in rd.fieldnames if c not in ("type",)]
        for r in rd:
            if r.get("type", "imu") == "imu" and r.get("tNanos"):
                t.append(int(r["tNanos"]))
                vals.append(r)
    return cols, vals, np.array(t, dtype=np.int64)


def process(session, slot, nominal_ms=10.0):
    sd = Path(session)
    raw = sd / f"raw_s{slot}.csv"
    parsed = sd / ("imu.csv" if slot == 1 else f"imu_s{slot}.csv")
    cb, R, nf, bad = read_raw(raw)
    res = retime(R, nf, nominal_ms * 1e6)
    frames = res["frames"]
    out = {"slot": slot, "callbacks": len(R), "frames": len(frames), "bad_callbacks": bad,
           "T_ms": res["T_ns"] / 1e6, "rate_hz": 1e9 / res["T_ns"], "segments": res["segments"],
           "lost_frames": res["lost_frames"], "steps": res["steps"]}
    L = res["L_ms"]
    out["L_p50"], out["L_p95"], out["L_max"] = (float(np.percentile(L, 50)),
                                                float(np.percentile(L, 95)), float(L.max()))
    joined = False
    pt = None
    if parsed.exists():
        cols, vals, pt = read_parsed(parsed)
        out["parsed_rows"] = len(vals)
        joined = len(vals) == len(frames)
    out["joined"] = joined
    outp = sd / f"imu_retimed_raw_{slot}.csv"
    header = ["frameIdx", "cbId", "indexInCallback", "rawArrivalNs", "retimedNs", "latencyMs", "segmentId"]
    if joined:
        header += [c for c in cols if c != "tNanos"]
    with open(outp, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(header)
        for i, fr in enumerate(frames):
            row = [fr[0], int(cb[fr[1]]), fr[2], fr[3], fr[4], f"{fr[5]:.3f}", fr[6]]
            if joined:
                row += [vals[i][c] for c in cols if c != "tNanos"]
            w.writerow(row)
    ret = np.array([fr[4] for fr in frames], dtype=np.int64)
    d_new = np.diff(ret) / 1e6
    out["retimed_dt_std_ms"] = float(d_new.std())
    # jitter of each time axis against a line fitted within segments (robust: MAD of residual)
    if pt is not None and len(pt) == len(ret):
        d_old = np.diff(pt) / 1e6
        out["parser_dt_p5_p95_ms"] = (float(np.percentile(d_old, 5)), float(np.percentile(d_old, 95)))
        out["parser_dt_std_ms"] = float(d_old.std())
        x = np.arange(len(pt), dtype=float)
        # parser time vs ideal line (one global lower-envelope fit): spread of residual
        a, s = _low_fit(x, (pt - pt[0]).astype(float))
        pr = (pt - pt[0]) - (a + s * x)
        out["parser_resid_ms_p5_p95"] = (float(np.percentile(pr, 5) / 1e6), float(np.percentile(pr, 95) / 1e6))
        diff = (pt - ret) / 1e6
        out["parser_minus_retimed_ms_p5_p50_p95"] = tuple(float(np.percentile(diff, q)) for q in (5, 50, 95))
    out["out"] = str(outp)
    return out


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("session")
    ap.add_argument("--slots", type=int, nargs="+", default=[1, 2])
    ap.add_argument("--period-ms", type=float, default=10.0)
    a = ap.parse_args(argv)
    for s in a.slots:
        if not (Path(a.session) / f"raw_s{s}.csv").exists():
            print(f"slot {s}: no raw file")
            continue
        o = process(a.session, s, a.period_ms)
        print(f"--- slot {s}")
        for k, v in o.items():
            print(f"{k}: {v}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
