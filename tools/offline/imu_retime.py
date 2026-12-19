"""Reconstruct a better sample time axis for IMU data that arrives in BLE bursts.

Model: the sensor has no device timestamp; tNanos is the phone clock at the BLE
callback. Samples with arrival gap < burst_gap_ms belong to one callback. The LAST
sample of a burst is assumed to be at its true time, earlier ones at -k/rate.
Loss: if the ideal start of a burst is more than ~1.5 periods after the previous
burst's last sample, round(gap/period)-1 samples are assumed lost (nothing invented;
the burst's first sample gets gapBefore=lost). A new segment starts at each loss.
Column fitTNanos: robust (lower-envelope, iterated) linear fit of arrival time vs
running sample index (loss-adjusted) inside each segment, as a cross-check.
Usage: imu_retime.py session_dir [--rate 100] [--out imu_retimed.csv]
"""
import argparse
import csv
import sys
from pathlib import Path

import numpy as np

BURST_GAP_MS = 2.0


def read_t(path):
    t = []
    with open(path, newline="") as f:
        for r in csv.DictReader(f):
            if r.get("type", "imu") == "imu" and r.get("tNanos"):
                t.append(int(r["tNanos"]))
    return np.array(t, dtype=np.int64)



def effective_period(t, rate=100.0, gap=None):
    """Session-wide lower-envelope slope of arrival time vs (loss-adjusted) index, ns/sample.

    Absorbs sensor clock error and any loss not already in `gap` (indistinguishable
    from arrival times alone). Falls back to nominal if implausible (>3% off).
    """
    n = len(t)
    nominal = 1e9 / rate
    if n < 50:
        return nominal
    x = np.arange(n, dtype=float)
    if gap is not None:
        x = x + np.cumsum(gap)
    y = t.astype(float) - t[0]
    slope = nominal
    for _ in range(8):
        r = y - slope * x
        low = r <= np.percentile(r, 25)
        slope = np.polyfit(x[low], y[low], 1)[0]
    return slope if abs(slope / nominal - 1) < 0.03 else nominal


def _steps(t, period, gap0, window, min_frac):
    """Residual loss steps (sequential, each step removed once found): floor of (t - k*period) after vs before each long arrival gap."""
    n = len(t)
    out = np.zeros(n, dtype=np.int64)
    k = np.arange(n) + np.cumsum(gap0)
    r = t.astype(np.float64) - k * period
    cand = np.flatnonzero(np.diff(t) > 1.5 * period) + 1
    for i in cand:
        before = r[max(0, i - window):i].min()
        after = r[i:min(n, i + window)].min()
        j = (after - before) / period
        if j >= min_frac:
            out[i] = int(round(j))
            r[i:] -= out[i] * period  # sequential: later candidates see the step already removed
    return out


def detect_loss(t, rate=100.0):
    """Per-sample count of samples assumed lost immediately BEFORE sample i.

    r_i = t_i - k_i*period = offset + loss*period + latency (latency >= 0, collapses to a
    floor whenever the BLE queue drains). A loss is a permanent step in the floor.
    Iterated: drift-corrected step detection -> re-estimate the period on loss-adjusted
    index -> detect again (a few rounds; no convergence proof, checked on tests only).
    Loss spread evenly below ~1 sample per window is NOT detectable (looks like clock error).
    """
    n = len(t)
    gap = np.zeros(n, dtype=np.int64)
    if n < 3:
        return gap
    for _ in range(4):  # period <-> loss fixed point: loss absorbed into the period is re-attributed
        pe = effective_period(t, rate, gap)
        gap = _steps(t, pe, np.zeros(n, dtype=np.int64), 100, 0.7)
    return gap


def retime(t, rate=100.0, burst_gap_ms=BURST_GAP_MS):
    """Burst rule retiming. Returns dict: retimed, burst, segment, gap, clamps."""
    n = len(t)
    period = 1e9 / rate
    burst = np.zeros(n, dtype=np.int64)
    if n:
        burst[1:] = np.cumsum(np.diff(t) >= burst_gap_ms * 1e6)
    gap = detect_loss(t, rate)
    seg = np.cumsum(gap > 0).astype(np.int64)
    retimed = np.zeros(n, dtype=np.int64)
    clamps = 0
    prev = None
    starts = np.flatnonzero(np.r_[True, np.diff(burst) != 0]) if n else []
    ends = list(starts[1:]) + [n]
    for s, e in zip(starts, ends):
        cnt = e - s
        times = float(t[e - 1]) - (cnt - 1 - np.arange(cnt)) * period
        if prev is not None and times[0] < prev + 0.5 * period:
            # previous burst arrived late relative to this one: keep order, minimal spacing
            times = times + (prev + 0.5 * period - times[0])
            clamps += 1
        retimed[s:e] = np.round(times).astype(np.int64)
        prev = times[-1]
    return dict(retimed=retimed, burst=burst, segment=seg, gap=gap, clamps=clamps)


def robust_fit(t, seg, gap, rate=100.0, pct=2.0):
    """Per-segment lower-envelope grid: time = c_seg + k*period (k = loss-adjusted index).

    Arrival >= true time, so c_seg is a low percentile of (t - k*period). The slope
    is the session-wide effective period (sensor clock error + spread loss).
    """
    n = len(t)
    period = effective_period(t, rate, gap)
    fit = np.zeros(n)
    k = np.arange(n, dtype=float) + np.cumsum(gap)
    for sg in np.unique(seg):
        m = seg == sg
        x, y = k[m] - k[m][0], t[m].astype(float) - t[m][0]
        c = np.percentile(y - period * x, pct)
        fit[m] = t[m][0] + c + period * x
    return np.round(fit).astype(np.int64)


def jitter_ms(times, rate=100.0, gap=None):
    """std (ms) of successive-interval error vs ideal period, excluding intervals spanning loss."""
    d = np.diff(times) / 1e6 - 1000.0 / rate
    if gap is not None:
        d = d[gap[1:] == 0]
    return float(np.std(d)) if len(d) else float("nan")


def process(session, rate, out_name, name="imu.csv"):
    p = Path(session) / name
    t = read_t(p)
    r = retime(t, rate)
    fit = robust_fit(t, r["segment"], r["gap"], rate)
    out = Path(session) / out_name if out_name else None
    if out is not None:
        with open(out, "w", newline="") as f:
            w = csv.writer(f)
            w.writerow(["tNanos", "retimedTNanos", "fitTNanos", "burstId", "segmentId", "gapFlag"])
            for i in range(len(t)):
                w.writerow([t[i], r["retimed"][i], fit[i], r["burst"][i], r["segment"][i], int(r["gap"][i])])
    dur = (t[-1] - t[0]) / 1e9 if len(t) > 1 else 0
    lost = int(r["gap"].sum())
    stats = dict(file=name, n=len(t), bursts=int(r["burst"].max()) + 1 if len(t) else 0,
                 lost=lost, segments=int(r["segment"].max()) + 1 if len(t) else 0,
                 rate_arrival=len(t) / dur if dur else 0, rate_with_loss=(len(t) + lost) / dur if dur else 0, effective_hz=1e9 / effective_period(t, rate, r["gap"]),
                 jitter_raw=jitter_ms(t, rate), jitter_retimed=jitter_ms(r["retimed"], rate, r["gap"]),
                 jitter_fit=jitter_ms(fit, rate, r["gap"]), clamps=r["clamps"],
                 retime_vs_fit_ms_std=float(np.std((r["retimed"] - fit) / 1e6)),
                 lat_p50_ms=float(np.percentile((t - fit) / 1e6, 50)), lat_p95_ms=float(np.percentile((t - fit) / 1e6, 95)),
                 lat_max_ms=float(np.max((t - fit) / 1e6)), lat_neg_frac=float(np.mean(t < fit)))
    return stats


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("session_dir")
    ap.add_argument("--rate", type=float, default=100.0)
    ap.add_argument("--out", default="imu_retimed.csv")
    a = ap.parse_args(argv)
    for name, out in (("imu.csv", a.out), ("imu_s2.csv", a.out.replace(".csv", "_s2.csv"))):
        if (Path(a.session_dir) / name).exists():
            s = process(a.session_dir, a.rate, out, name)
            print(Path(a.session_dir).name, " ".join(f"{k}={v:.3f}" if isinstance(v, float) else f"{k}={v}" for k, v in s.items()))


if __name__ == "__main__":
    main()
