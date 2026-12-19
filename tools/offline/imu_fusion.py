"""Offline 6-axis IMU fusion demo (course work): Madgwick vs complementary (Mahony-style) filter.

Usage:
  imu_fusion.py SESSION_DIR [--sensor s1|s2] [--out fused.csv] [--dt fixed|real]
                [--beta 0.1] [--kp 1.0] [--gate 0.0] [--max-dt 0.1]

Frames / conventions
  * Body frame = sensor frame. Quaternion q = (w,x,y,z) rotates body -> world (z up).
  * Accelerometer at rest reads +1 g "up" in the body frame, i.e. a_body = R^T [0,0,1].
  * roll/pitch use the ZYX convention that matches the WitMotion onboard angles
    (checked on real data: a = (-sin(pitch), sin(roll)cos(pitch), cos(roll)cos(pitch))).
  * Yaw is NOT estimated meaningfully (no magnetometer recorded) and never compared.
  * Near |pitch| = 90 deg roll is ill-defined (gimbal lock), so we additionally report the
    gravity-direction (tilt) error, which is free of that singularity.
Only numpy is used.
"""

import argparse
import csv
import math
import sys
from pathlib import Path

import numpy as np

G = 9.80665
NS = 1e-9


# ---------------------------------------------------------------- IO
def read_imu_csv(path):
    """Return dict with t (s, from first sample), acc (g), gyro (dps), rp (onboard roll,pitch deg)."""
    rows = []
    with open(path, newline="") as f:
        for r in csv.DictReader(f):
            if r.get("type") != "imu":
                continue
            try:
                vals = [float(r[k]) for k in ("tNanos", "axG", "ayG", "azG", "gxDps", "gyDps", "gzDps",
                                              "rollDeg", "pitchDeg", "yawDeg")]
            except (ValueError, TypeError, KeyError):
                continue
            if all(math.isfinite(v) for v in vals):
                rows.append(vals)
    if len(rows) < 10:
        raise ValueError(f"{path}: too few valid rows ({len(rows)})")
    a = np.array(rows)
    order = np.argsort(a[:, 0], kind="stable")
    a = a[order]
    t = (a[:, 0] - a[0, 0]) * NS
    return {"t": t, "acc": a[:, 1:4], "gyro": a[:, 4:7], "rp": a[:, 7:9], "yaw": a[:, 9]}


# ---------------------------------------------------------------- time axis
def time_steps(t, mode="real", max_dt=0.1):
    """dt[i] = time from sample i-1 to i (dt[0]=0). 'fixed' = mean spacing, ignores arrival jitter."""
    n = len(t)
    if mode == "fixed":
        dt = np.full(n, (t[-1] - t[0]) / (n - 1))
    else:
        dt = np.diff(t, prepend=t[0])
        dt = np.clip(dt, 0.0, max_dt)  # long gaps: do not integrate a stale gyro sample for seconds
    dt[0] = 0.0
    return dt


# ---------------------------------------------------------------- static window / bias
def find_static_window(t, acc, gyro, block_s=0.5, acc_std_g=0.02, gyro_std_dps=1.5, acc_norm_tol=0.05,
                       min_len_s=1.0, search_s=15.0):
    """Return (i0, i1) sample range of the first static run >= min_len_s within search_s, else the
    longest static run, else None. Static block: low acc/gyro std and |acc| close to 1 g."""
    n = len(t)
    blocks = []
    start = t[0]
    while start + block_s <= t[-1] + 1e-9:
        i0 = int(np.searchsorted(t, start))
        i1 = int(np.searchsorted(t, start + block_s))
        if i1 - i0 >= 5:
            an = np.linalg.norm(acc[i0:i1], axis=1)
            ok = (an.std() < acc_std_g and abs(an.mean() - 1.0) < acc_norm_tol
                  and gyro[i0:i1].std(axis=0).max() < gyro_std_dps)
        else:
            ok = False
        blocks.append((i0, i1, ok))
        start += block_s
    runs, cur = [], None
    for i0, i1, ok in blocks:
        if ok:
            cur = [i0, i1] if cur is None else [cur[0], i1]
        elif cur is not None:
            runs.append(tuple(cur))
            cur = None
    if cur is not None:
        runs.append(tuple(cur))
    if not runs:
        return None
    for r in runs:
        if t[r[0]] <= search_s and t[min(r[1], n) - 1] - t[r[0]] >= min_len_s:
            return r
    return max(runs, key=lambda r: r[1] - r[0])


def estimate_bias(t, acc, gyro):
    win = find_static_window(t, acc, gyro)
    if win is None:
        return np.zeros(3), None
    i0, i1 = win
    return gyro[i0:i1].mean(axis=0), win


# ---------------------------------------------------------------- quaternion helpers
def qmul(a, b):
    w1, x1, y1, z1 = a
    w2, x2, y2, z2 = b
    return np.array([w1 * w2 - x1 * x2 - y1 * y2 - z1 * z2,
                     w1 * x2 + x1 * w2 + y1 * z2 - z1 * y2,
                     w1 * y2 - x1 * z2 + y1 * w2 + z1 * x2,
                     w1 * z2 + x1 * y2 - y1 * x2 + z1 * w2])


def q_from_accel(a):
    """Shortest rotation body->world making measured up-vector a map to world z (yaw = 0)."""
    n = np.linalg.norm(a)
    if n < 1e-6:
        return np.array([1.0, 0, 0, 0])
    a = a / n
    # gravity up in body = a ; want q with R^T z = a. Use roll/pitch from accel, yaw 0.
    roll = math.atan2(a[1], a[2])
    pitch = math.atan2(-a[0], math.hypot(a[1], a[2]))
    return q_from_euler(roll, pitch, 0.0)


def q_from_euler(roll, pitch, yaw):
    cr, sr = math.cos(roll / 2), math.sin(roll / 2)
    cp, sp = math.cos(pitch / 2), math.sin(pitch / 2)
    cy, sy = math.cos(yaw / 2), math.sin(yaw / 2)
    return np.array([cr * cp * cy + sr * sp * sy,
                     sr * cp * cy - cr * sp * sy,
                     cr * sp * cy + sr * cp * sy,
                     cr * cp * sy - sr * sp * cy])


def q_to_roll_pitch(q):
    w, x, y, z = q
    roll = math.atan2(2 * (w * x + y * z), 1 - 2 * (x * x + y * y))
    pitch = math.asin(max(-1.0, min(1.0, 2 * (w * y - z * x))))
    return math.degrees(roll), math.degrees(pitch)


def q_rotate_to_world(q, v):
    w, x, y, z = q
    # R(q) v for body->world
    r = np.array([
        [1 - 2 * (y * y + z * z), 2 * (x * y - w * z), 2 * (x * z + w * y)],
        [2 * (x * y + w * z), 1 - 2 * (x * x + z * z), 2 * (y * z - w * x)],
        [2 * (x * z - w * y), 2 * (y * z + w * x), 1 - 2 * (x * x + y * y)]])
    return r @ v


def up_in_body(q):
    w, x, y, z = q
    return np.array([2 * (x * z - w * y), 2 * (w * x + y * z), 1 - 2 * (x * x + y * y)])


def up_from_rp(roll_deg, pitch_deg):
    r, p = np.radians(roll_deg), np.radians(pitch_deg)
    return np.stack([-np.sin(p), np.sin(r) * np.cos(p), np.cos(r) * np.cos(p)], axis=-1)


# ---------------------------------------------------------------- filters
def _accel_ok(a, gate):
    if gate <= 0:
        return True
    return abs(np.linalg.norm(a) - 1.0) <= gate


def gyro_integrate(t_dt, acc, gyro_rad, q0):
    """Pure gyro integration (no accel correction)."""
    n = len(t_dt)
    q = q0.copy()
    out = np.empty((n, 4))
    out[0] = q
    for i in range(1, n):
        q = q + 0.5 * qmul(q, np.array([0.0, *gyro_rad[i]])) * t_dt[i]
        q /= np.linalg.norm(q)
        out[i] = q
    return out


def madgwick(dt, acc, gyro_rad, q0, beta=0.1, gate=0.0):
    n = len(dt)
    q = q0.copy()
    out = np.empty((n, 4))
    out[0] = q
    for i in range(1, n):
        w, x, y, z = q
        qdot = 0.5 * qmul(q, np.array([0.0, *gyro_rad[i]]))
        a = acc[i]
        an = np.linalg.norm(a)
        if an > 1e-6 and _accel_ok(a, gate):
            a = a / an
            f = np.array([2 * (x * z - w * y) - a[0],
                          2 * (w * x + y * z) - a[1],
                          2 * (0.5 - x * x - y * y) - a[2]])
            j = np.array([[-2 * y, 2 * z, -2 * w, 2 * x],
                          [2 * x, 2 * w, 2 * z, 2 * y],
                          [0.0, -4 * x, -4 * y, 0.0]])
            step = j.T @ f
            sn = np.linalg.norm(step)
            if sn > 0:
                qdot = qdot - beta * step / sn
        q = q + qdot * dt[i]
        q /= np.linalg.norm(q)
        out[i] = q
    return out


def complementary(dt, acc, gyro_rad, q0, kp=1.0, gate=0.0):
    """Mahony-style complementary filter: omega += kp * (a_meas x a_pred); crossover ~ kp rad/s."""
    n = len(dt)
    q = q0.copy()
    out = np.empty((n, 4))
    out[0] = q
    for i in range(1, n):
        om = gyro_rad[i].copy()
        a = acc[i]
        an = np.linalg.norm(a)
        if an > 1e-6 and _accel_ok(a, gate):
            om = om + kp * np.cross(a / an, up_in_body(q))
        q = q + 0.5 * qmul(q, np.array([0.0, *om])) * dt[i]
        q /= np.linalg.norm(q)
        out[i] = q
    return out


# ---------------------------------------------------------------- analysis
def rp_series(qs):
    return np.array([q_to_roll_pitch(q) for q in qs])


def wrap180(d):
    return (d + 180.0) % 360.0 - 180.0


def rms(x):
    x = np.asarray(x)
    return float(np.sqrt(np.mean(x ** 2))) if x.size else float("nan")


def angle_between_deg(u, v):
    u = u / np.linalg.norm(u, axis=1, keepdims=True)
    v = v / np.linalg.norm(v, axis=1, keepdims=True)
    return np.degrees(np.arccos(np.clip((u * v).sum(1), -1, 1)))


def compare_with_onboard(est_rp, qs, onboard_rp, mask_swing, skip=0):
    d = wrap180(est_rp - onboard_rp)
    tilt = angle_between_deg(np.array([up_in_body(q) for q in qs]), up_from_rp(onboard_rp[:, 0], onboard_rp[:, 1]))
    sw = mask_swing
    ns = ~mask_swing
    safe = np.abs(onboard_rp[:, 1]) < 75  # roll trustworthy away from gimbal lock
    sl = np.arange(len(d)) >= skip
    return {
        "roll_all": rms(d[sl, 0]), "pitch_all": rms(d[sl, 1]),
        "roll_swing": rms(d[sw & sl, 0]), "pitch_swing": rms(d[sw & sl, 1]),
        "roll_calm": rms(d[ns & sl, 0]), "pitch_calm": rms(d[ns & sl, 1]),
        "roll_pitchlt75": rms(d[safe & sl, 0]) if (safe & sl).any() else float("nan"),
        "tilt_all": rms(tilt[sl]), "tilt_swing": rms(tilt[sw & sl]), "tilt_calm": rms(tilt[ns & sl]),
        "tilt_max": float(tilt[sl].max()),
    }


def detect_swings(t, gyro, thr_dps=300.0, merge_s=0.4, min_len_s=0.08, pad_s=0.15):
    gn = np.linalg.norm(gyro, axis=1)
    hot = gn > thr_dps
    idx = np.flatnonzero(hot)
    if idx.size == 0:
        return []
    groups, s, p = [], idx[0], idx[0]
    for i in idx[1:]:
        if t[i] - t[p] > merge_s:
            groups.append((s, p))
            s = i
        p = i
    groups.append((s, p))
    out = []
    for a, b in groups:
        if t[b] - t[a] < min_len_s:
            continue
        a2 = int(np.searchsorted(t, t[a] - pad_s))
        b2 = int(np.searchsorted(t, t[b] + pad_s))
        out.append((a2, min(b2, len(t) - 1)))
    return out


def linear_acceleration(qs, acc_g):
    """World-frame linear acceleration in m/s^2 (gravity removed): R a*g - [0,0,g]."""
    out = np.empty_like(acc_g)
    for i, q in enumerate(qs):
        out[i] = q_rotate_to_world(q, acc_g[i]) * G - np.array([0, 0, G])
    return out


def swing_peaks(t, swings, lin, gyro, acc):
    rows = []
    for k, (a, b) in enumerate(swings, 1):
        ln = np.linalg.norm(lin[a:b + 1], axis=1)
        rows.append({"n": k, "t0": float(t[a]), "dur": float(t[b] - t[a]),
                     "peak_lin_ms2": float(ln.max()), "peak_gyro_dps": float(np.linalg.norm(gyro[a:b + 1], axis=1).max()),
                     "peak_acc_g": float(np.linalg.norm(acc[a:b + 1], axis=1).max()),
                     "acc_sat": bool((np.abs(acc[a:b + 1]) >= 15.9).any()),
                     "gyro_sat": bool((np.abs(gyro[a:b + 1]) >= 1990).any())})
    return rows


# ---------------------------------------------------------------- pipeline
def run(data, dt_mode="fixed", beta=0.1, kp=1.0, gate=0.0, max_dt=0.1, use_bias=True):
    t, acc, gyro = data["t"], data["acc"], data["gyro"]
    bias, win = estimate_bias(t, acc, gyro)
    if not use_bias:
        bias = np.zeros(3)
    g_rad = np.radians(gyro - bias)
    dt = time_steps(t, dt_mode, max_dt)
    # initial orientation from the static window (mean accel) or first samples
    if win is not None:
        a0 = acc[win[0]:win[1]].mean(axis=0)
    else:
        a0 = acc[:20].mean(axis=0)
    q0 = q_from_accel(a0)
    res = {"bias": bias, "win": win, "dt": dt, "q0": q0}
    res["madgwick"] = madgwick(dt, acc, g_rad, q0, beta, gate)
    res["comp"] = complementary(dt, acc, g_rad, q0, kp, gate)
    res["gyro_only"] = gyro_integrate(dt, acc, g_rad, q0)
    res["gyro_only_nobias"] = gyro_integrate(dt, acc, np.radians(gyro), q0)
    return res


def report(data, res, dt_mode, out=sys.stdout):
    t = data["t"]
    onboard = data["rp"]
    swings = detect_swings(t, data["gyro"])
    mask = np.zeros(len(t), bool)
    for a, b in swings:
        mask[a:b + 1] = True
    win = res["win"]
    p = lambda *a: print(*a, file=out)
    p(f"samples={len(t)} duration={t[-1]:.2f}s dt mode={dt_mode} swings detected={len(swings)} "
      f"(swing samples {mask.sum()})")
    d = np.diff(t)
    p(f"timestamp dt: median={np.median(d)*1e3:.2f}ms mean={d.mean()*1e3:.2f}ms max={d.max()*1e3:.0f}ms "
      f"gaps>50ms={int((d > 0.05).sum())}")
    if win:
        p(f"static window: samples {win[0]}..{win[1]} = {t[win[0]]:.2f}-{t[win[1]-1]:.2f}s")
    else:
        p("static window: NOT FOUND (bias = 0)")
    p(f"gyro bias (dps) = {res['bias'][0]:+.3f} {res['bias'][1]:+.3f} {res['bias'][2]:+.3f}")
    p("")
    p(f"{'method':<22}{'roll':>8}{'pitch':>8}{'roll sw':>9}{'pitch sw':>9}{'roll<75':>9}{'tilt':>8}{'tilt sw':>9}{'tilt max':>9}")
    p("(RMS diff vs sensor onboard, degrees; sw = during swings; roll<75 = samples with |onboard pitch|<75)")
    rows = {}
    for key, name in (("madgwick", "Madgwick"), ("comp", "Complementary"),
                      ("gyro_only", "Gyro-only (bias fix)"), ("gyro_only_nobias", "Gyro-only (raw)")):
        rp = rp_series(res[key])
        c = compare_with_onboard(rp, res[key], onboard, mask)
        rows[key] = c
        p(f"{name:<22}{c['roll_all']:8.2f}{c['pitch_all']:8.2f}{c['roll_swing']:9.2f}{c['pitch_swing']:9.2f}"
          f"{c['roll_pitchlt75']:9.2f}{c['tilt_all']:8.2f}{c['tilt_swing']:9.2f}{c['tilt_max']:9.1f}")
    # drift: tilt error growth of gyro-only at the session end (last 5 s mean)
    p("")
    for key, name in (("gyro_only", "gyro-only (bias fix)"), ("gyro_only_nobias", "gyro-only (raw)")):
        tl = angle_between_deg(np.array([up_in_body(q) for q in res[key]]), up_from_rp(onboard[:, 0], onboard[:, 1]))
        end = t > t[-1] - 5
        p(f"{name}: tilt error vs onboard, last 5 s mean = {tl[end].mean():.1f} deg "
          f"(first 2 s mean = {tl[t < 2].mean():.1f})")
    p("yaw: not compared (no raw magnetometer recorded; onboard yaw is mag-aided, gyro-only yaw drifts).")
    p("")
    lin = linear_acceleration(res["madgwick"], data["acc"])
    peaks = swing_peaks(t, swings, lin, data["gyro"], data["acc"])
    p(f"{'swing':>5}{'t0 s':>8}{'dur s':>7}{'peak lin m/s2':>15}{'peak |a| g':>12}{'peak gyro dps':>15}  sat")
    for r in peaks:
        sat = ("A" if r["acc_sat"] else "") + ("G" if r["gyro_sat"] else "")
        p(f"{r['n']:>5}{r['t0']:8.2f}{r['dur']:7.2f}{r['peak_lin_ms2']:15.1f}{r['peak_acc_g']:12.2f}{r['peak_gyro_dps']:15.0f}  {sat}")
    p("(lin acc = Madgwick orientation; A/G = accel/gyro hit the sensor range, so peaks are lower bounds)")
    return rows, peaks, mask, lin


def write_csv(path, data, res, lin):
    rp_m, rp_c = rp_series(res["madgwick"]), rp_series(res["comp"])
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["t_s", "axG", "ayG", "azG", "gxDps", "gyDps", "gzDps", "onboard_roll", "onboard_pitch",
                    "mad_roll", "mad_pitch", "comp_roll", "comp_pitch", "lin_x", "lin_y", "lin_z"])
        for i in range(len(data["t"])):
            w.writerow([f"{data['t'][i]:.6f}", *[f"{v:.5f}" for v in data["acc"][i]], *[f"{v:.4f}" for v in data["gyro"][i]],
                        *[f"{v:.3f}" for v in data["rp"][i]], f"{rp_m[i,0]:.3f}", f"{rp_m[i,1]:.3f}",
                        f"{rp_c[i,0]:.3f}", f"{rp_c[i,1]:.3f}", *[f"{v:.4f}" for v in lin[i]]])


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("session_dir")
    ap.add_argument("--sensor", choices=["s1", "s2"], default="s1")
    ap.add_argument("--out")
    ap.add_argument("--dt", choices=["real", "fixed"], default="fixed", help="fixed = mean spacing (better on BLE-burst timestamps)")
    ap.add_argument("--beta", type=float, default=0.1, help="Madgwick gain")
    ap.add_argument("--kp", type=float, default=1.0, help="complementary gain (rad/s)")
    ap.add_argument("--gate", type=float, default=0.0, help="ignore accel when ||a|-1| > gate g (0 = off)")
    ap.add_argument("--max-dt", type=float, default=0.1)
    ap.add_argument("--compare-dt", action="store_true", help="also print the other dt mode")
    a = ap.parse_args(argv)
    f = Path(a.session_dir) / ("imu.csv" if a.sensor == "s1" else "imu_s2.csv")
    data = read_imu_csv(f)
    modes = [a.dt] + ([("fixed" if a.dt == "real" else "real")] if a.compare_dt else [])
    for m in modes:
        print(f"===== {f.name} =====")
        res = run(data, m, a.beta, a.kp, a.gate, a.max_dt)
        _, _, _, lin = report(data, res, m)
        if a.out and m == a.dt:
            write_csv(a.out, data, res, lin)
            print(f"wrote {a.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
