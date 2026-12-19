#!/usr/bin/env python3
"""IMU-anchored audio sync: video.mp4's audio track vs IMU racket-clap taps -> offset to the phone clock.

Usage: audio_taps.py session_dir [--wav x.wav] [--out audio_sync.json] [--tol-ms 25] [--jerk 4.0 2.5]

Relation: phone_time(t_mp4) = videoStartNanos + t_mp4 + offset; offset = median(imuTap - audioOnset) = IMU lag.
Method
 1. Audio: video.mp4 -> 16-bit mono 16 kHz WAV (`afconvert -f WAVE -d LEI16@16000 -c 1`, or --wav).
 2. IMU taps (imu.csv / imu_s2.csv, type=='imu'): jerk |a[i]-a[i-1]| >= threshold (tried: 4.0 g, then 2.5 g), 150 ms
    refractory. Time = tNanos (phone arrival time). The IMU is the anchor, audio is NOT searched globally.
 3. For every IMU tap look in the audio window [tap-0.40 s, tap+0.05 s] (IMU arrival lags the sound by BLE latency).
    Envelope = 1-ms max of |first difference|. Up to 3 peaks per window (>=30 ms apart) are candidates; a candidate is
    kept only if impulsive: peak >= impulse_ratio * RMS of the local envelope (+-1 s, +-40 ms around the peak
    excluded) and peak >= min_abs. Onset = first sample >= 20 % of the peak within 30 ms before it (62 us at 16 kHz).
 4. lag = tap - onset per pair. Consensus: the lag value supported by the most distinct taps within +-tol (ties: sum of
    impulsiveness); members must be within max(tol, 3*1.4826*MAD) of the median (iterated outlier rejection).
    Per sensor: median lag, MAD, count, per-tap values. A second cluster >2 s after (or before) the first is the
    start/end group; drift = end median - start median. s2 - s1 = difference of the sensor medians.
 5. Confidence: none (<3 consistent pairs), medium (>=3), high (>=5 and MAD <= 5 ms). The spread is always reported;
    do not read precision finer than the spread.
Residual error not removed: sound travel (~2.9 ms/m), BLE jitter (tens of ms, the very thing measured), IMU 10 ms
sampling, AAC priming alignment (assumed). Synthetic tests prove logic only.
"""
import argparse, csv, json, os, subprocess, sys, tempfile, wave
import numpy as np


# ---------------- audio ----------------
def extract_wav(mp4, wav):
    r = subprocess.run(["afconvert", "-f", "WAVE", "-d", "LEI16@16000", "-c", "1", mp4, wav],
                       capture_output=True, text=True)
    if r.returncode != 0 or not os.path.exists(wav):
        raise RuntimeError("afconvert failed (no audio track?): " + r.stderr.strip())


def read_wav(path):
    """Minimal RIFF reader (stdlib `wave` rejects afconvert's WAVE_FORMAT_EXTENSIBLE 0xFFFE). 16-bit PCM only."""
    import struct
    with open(path, "rb") as f:
        b = f.read()
    if b[:4] != b"RIFF" or b[8:12] != b"WAVE":
        raise ValueError("not a RIFF/WAVE file")
    p, fmt, data = 12, None, None
    while p + 8 <= len(b):
        cid, sz = b[p:p + 4], struct.unpack("<I", b[p + 4:p + 8])[0]
        body = b[p + 8:p + 8 + sz]
        if cid == b"fmt ":
            fmt = struct.unpack("<HHIIHH", body[:16])
        elif cid == b"data":
            data = body if sz != 0xFFFFFFFF else b[p + 8:]
            break
        p += 8 + sz + (sz & 1)
    if fmt is None or data is None:
        raise ValueError("fmt/data chunk missing")
    tag, ch, sr, _, _, bits = fmt
    if bits != 16 or tag not in (1, 0xFFFE):
        raise ValueError("need 16-bit PCM WAV")
    x = np.frombuffer(data[:len(data) // 2 * 2], dtype="<i2").astype(np.float64) / 32768.0
    if ch > 1:
        x = x[:len(x) // ch * ch].reshape(-1, ch).mean(axis=1)
    return x, sr


def detect_onsets(x, sr, refractory_s=0.030, k_mad=12.0, peak_frac=0.10):
    """Return onset times (s, audio timeline). Pure numpy."""
    if len(x) < sr // 10:
        return []
    d = np.diff(x, prepend=x[0])
    hop = max(1, int(round(sr * 0.001)))
    n = len(d) // hop
    env = np.sqrt((d[:n * hop].reshape(n, hop) ** 2).mean(axis=1))
    med = np.median(env)
    mad = np.median(np.abs(env - med)) + 1e-9
    thr = max(med + k_mad * mad, peak_frac * env.max(), 1e-5)
    if env.max() < 1e-4:
        return []
    cand = [i for i in range(1, n - 1) if env[i] >= thr and env[i] >= env[i - 1] and env[i] > env[i + 1]]
    # refractory: keep strongest in each cluster separated by < refractory
    peaks = []
    r = max(1, int(round(refractory_s / 0.001)))
    for i in cand:
        if peaks and i - peaks[-1] < r:
            if env[i] > env[peaks[-1]]:
                peaks[-1] = i
        else:
            peaks.append(i)
    out = []
    for p in peaks:
        a, b = max(0, (p - 30) * hop), min(len(d), (p + 2) * hop)
        seg = np.abs(d[a:b])
        lim = 0.2 * seg.max()
        j = int(np.argmax(seg >= lim))
        out.append((a + j) / sr)
    # second refractory pass on refined times
    res = []
    for t in out:
        if not res or t - res[-1] >= refractory_s:
            res.append(t)
    return res


# ---------------- IMU ----------------
def load_imu(path):
    t, a = [], []
    with open(path, newline="") as f:
        for row in csv.DictReader(f):
            if row.get("type") != "imu":
                continue
            try:
                t.append(int(row["tNanos"]))
                a.append((float(row["axG"]), float(row["ayG"]), float(row["azG"])))
            except (ValueError, KeyError):
                continue
    return np.array(t, dtype=np.int64), np.array(a, dtype=np.float64).reshape(-1, 3)


def detect_imu_taps(t, a, jerk_g=2.5, refractory_s=0.150):
    """Phone-clock seconds (float, relative to t0 returned separately via ns) of jerk taps. Returns ns array."""
    if len(t) < 2:
        return np.zeros(0, dtype=np.int64)
    j = np.linalg.norm(np.diff(a, axis=0), axis=1)
    taps, last = [], None
    for i in np.nonzero(j >= jerk_g)[0] + 1:
        if last is None or (t[i] - last) / 1e9 >= refractory_s:
            taps.append(int(t[i]))
            last = int(t[i])
    return np.array(taps, dtype=np.int64)


# ---------------- IMU-anchored matching ----------------
WIN_BEFORE, WIN_AFTER = 0.40, 0.05


def envelope(x, sr):
    """1-ms max |first difference|, plus the diff signal."""
    d = np.diff(x, prepend=x[0])
    hop = max(1, int(round(sr * 0.001)))
    n = len(d) // hop
    return np.abs(d[:n * hop]).reshape(n, hop).max(axis=1), d, hop


def window_candidates(env, d, sr, hop, tap_s, n_cand=3, impulse_ratio=8.0, min_abs=0.02):
    """Impulsive audio transients in [tap-0.40, tap+0.05]. Returns list of dict(onset_s, ratio, peak)."""
    ms = 1000.0 * hop / sr
    a = int(max(0, (tap_s - WIN_BEFORE) * 1000 / ms)); b = int(min(len(env), (tap_s + WIN_AFTER) * 1000 / ms))
    if b - a < 5:
        return []
    w = env[a:b]
    order = np.argsort(-w)
    picked = []
    for i in order:
        if len(picked) >= n_cand or w[i] < min_abs:
            break
        if all(abs(int(i) - p) >= 30 for p in picked):
            picked.append(int(i))
    out = []
    for i in picked:
        g = a + i
        lo, hi = max(0, g - 1000), min(len(env), g + 1000)
        loc = np.concatenate([env[lo:max(lo, g - 40)], env[min(hi, g + 40):hi]])
        rms = float(np.sqrt(np.mean(loc ** 2))) + 1e-9 if len(loc) else 1e-9
        ratio = float(env[g] / rms)
        if ratio < impulse_ratio:
            continue
        s0, s1 = max(0, (g - 30) * hop), min(len(d), (g + 2) * hop)
        seg = np.abs(d[s0:s1])
        j = int(np.argmax(seg >= 0.2 * seg.max()))
        out.append({"onset_s": (s0 + j) / sr, "ratio": ratio, "peak": float(env[g])})
    return out


def _mad(v):
    v = np.asarray(v, float)
    return float(np.median(np.abs(v - np.median(v)))) if len(v) else 0.0


def best_cluster(pairs, tol, exclude=None):
    """pairs: list of dict(tap_i, lag_s, ratio, ...). Returns list of chosen pairs (one per tap) or []."""
    pool = [p for p in pairs if exclude is None or exclude(p)]
    if not pool:
        return []
    best, best_key = [], (0, 0.0)
    for c in pool:
        mem = [p for p in pool if abs(p["lag_s"] - c["lag_s"]) <= tol]
        by_tap = {}
        for p in mem:
            q = by_tap.get(p["tap_i"])
            if q is None or abs(p["lag_s"] - c["lag_s"]) < abs(q["lag_s"] - c["lag_s"]):
                by_tap[p["tap_i"]] = p
        mem = list(by_tap.values())
        key = (len(mem), sum(p["ratio"] for p in mem))
        if key > best_key:
            best, best_key = mem, key
    # iterated outlier rejection around the median
    for _ in range(5):
        if len(best) < 3:
            break
        lags = np.array([p["lag_s"] for p in best]); med = np.median(lags)
        lim = max(tol, 3 * 1.4826 * _mad(lags))
        keep = [p for p in best if abs(p["lag_s"] - med) <= lim]
        if len(keep) == len(best):
            break
        best = keep
    return best


def group_stats(g):
    lags = np.array([p["lag_s"] for p in g]) * 1000
    return {"n": len(g), "median_ms": float(np.median(lags)), "mad_ms": _mad(lags),
            "min_ms": float(lags.min()), "max_ms": float(lags.max())}


def sync_sensor(env_pack, taps_ns, video_start_ns, tol=0.015, impulse_ratio=8.0):
    env, d, sr, hop = env_pack
    if len(taps_ns) == 0:
        return {"ok": False, "reason": "no IMU taps", "n_taps": 0, "confidence": "none"}
    tap_t = (np.asarray(taps_ns, dtype=np.int64) - video_start_ns) / 1e9   # IMU tap time on the video timeline
    pairs = []
    for i, tt in enumerate(tap_t):
        if tt < 0:
            continue
        for c in window_candidates(env, d, sr, hop, tt, impulse_ratio=impulse_ratio):
            pairs.append({"tap_i": i, "tap_s": float(tt), "audio_s": c["onset_s"], "lag_s": float(tt - c["onset_s"]),
                          "ratio": c["ratio"], "peak": c["peak"]})
    out = {"n_taps": int(len(taps_ns)), "n_pairs_candidates": len(pairs), "tol_ms": tol * 1000}
    g1 = best_cluster(pairs, tol)
    if len(g1) < 3:
        out.update(ok=False, confidence="none", n_matched=len(g1), reason="<3 consistent impulsive pairs",
                   candidates=[{k: round(v, 4) if isinstance(v, float) else v for k, v in p.items()} for p in pairs][:40])
        return out
    # isolated members (no other member within 2 s) are coincidences in loud noise: demote them
    def time_groups(g):
        g = sorted(g, key=lambda p: p["tap_s"]); out_, cur = [], []
        for p in g:
            if cur and p["tap_s"] - cur[-1]["tap_s"] > 2.0:
                out_.append(cur); cur = []
            cur.append(p)
        if cur:
            out_.append(cur)
        return out_
    tg = time_groups(g1)
    isolated = [p for grp in tg if len(grp) < 2 for p in grp]
    tg = [grp for grp in tg if len(grp) >= 2]
    g1 = [p for grp in tg for p in grp]
    if len(g1) < 3:
        out.update(ok=False, confidence="none", n_matched=len(g1), reason="<3 consistent impulsive pairs in time-groups of >=2",
                   candidates=[{k: round(v, 4) if isinstance(v, float) else v for k, v in p.items()} for p in pairs][:40])
        return out
    t1 = [p["tap_s"] for p in g1]
    g2 = best_cluster(pairs, tol, lambda p: all(abs(p["tap_s"] - t) > 2.0 for t in t1))
    g2 = [p for grp in time_groups(g2) if len(grp) >= 2 for p in grp]   # end group must be time-compact too
    g2 = g2 if len(g2) >= 2 else []
    out["isolated_demoted"] = [{"tap_s": round(p["tap_s"], 3), "lag_ms": round(p["lag_s"] * 1000, 1)} for p in isolated]
    st = group_stats(g1)
    rejected = [p for p in pairs if p not in g1 and p not in g2]
    out.update(ok=True, n_matched=len(g1), offset_ms=st["median_ms"], mad_ms=st["mad_ms"],
               spread_ms=[st["min_ms"], st["max_ms"]], residual_ms=[(p["lag_s"] * 1000 - st["median_ms"]) for p in g1],
               pairs=[{"tap_s": round(p["tap_s"], 3), "audio_s": round(p["audio_s"], 4), "lag_ms": round(p["lag_s"] * 1000, 1),
                       "impulse_ratio": round(p["ratio"], 1)} for p in g1],
               confidence="high" if (len(g1) >= 5 and st["mad_ms"] <= 5) else "medium")
    out["precision_note"] = ("lag spread (max-min) %.0f ms, MAD %.1f ms over %d taps: treat the offset as +-%.0f ms, not finer"
                             % (st["max_ms"] - st["min_ms"], st["mad_ms"], len(g1), max(10.0, (st["max_ms"] - st["min_ms"]) / 2)))
    if len(tg) >= 2:
        a, b = tg[0], tg[-1]
    elif g2:
        a, b = sorted([g1, g2], key=lambda g: np.mean([p["tap_s"] for p in g]))
    else:
        a = b = None
    if a is not None:
        sa, sb = group_stats(a), group_stats(b)
        out.update(start_offset_ms=sa["median_ms"], end_offset_ms=sb["median_ms"], drift_ms=sb["median_ms"] - sa["median_ms"],
                   n_start=sa["n"], n_end=sb["n"],
                   drift_ppm=(sb["median_ms"] - sa["median_ms"]) / (np.mean([p["tap_s"] for p in b]) - np.mean([p["tap_s"] for p in a])) * 1000.0)
    else:
        # single end candidate: the late pair whose lag is nearest the start median (indicative only)
        late = [p for p in pairs if p["tap_s"] > max(t1) + 10.0 and p["ratio"] >= 15 and abs(p["lag_s"] * 1000 - st["median_ms"]) < 150]
        if late:
            p = max(late, key=lambda p: p["ratio"])
            out["end_single_candidate"] = {"tap_s": round(p["tap_s"], 3), "audio_s": round(p["audio_s"], 4),
                                           "lag_ms": round(p["lag_s"] * 1000, 1), "ratio": round(p["ratio"], 1),
                                           "note": "one pair only; not used for drift"}
    out["n_rejected_pairs"] = len(rejected)
    return out


def analyse(session_dir, wav=None, tol_ms=25.0, jerks=(4.0, 2.5)):
    tol = tol_ms / 1000.0
    meta = {}
    mp = os.path.join(session_dir, "meta.json")
    if os.path.exists(mp):
        meta = json.load(open(mp))
    vstart = int(meta["videoStartNanos"]) if "videoStartNanos" in meta else None
    if wav is None:
        tmp = tempfile.mkdtemp(prefix="audio_taps_")
        wav = os.path.join(tmp, "a.wav")
        extract_wav(os.path.join(session_dir, "video.mp4"), wav)
    x, sr = read_wav(wav)
    env, d, hop = envelope(x, sr)
    pack = (env, d, sr, hop)
    res = {"session": os.path.abspath(session_dir), "audio_duration_s": len(x) / sr, "sample_rate": sr,
           "n_global_onsets_info": len(detect_onsets(x, sr)), "tol_ms": tol_ms, "sensors": {}}
    if vstart is None:
        res["error"] = "meta.json lacks videoStartNanos"
        return res
    for name in ("imu.csv", "imu_s2.csv"):
        p = os.path.join(session_dir, name)
        if not os.path.exists(p):
            continue
        t, a = load_imu(p)
        runs = {}
        for jg in jerks:
            taps = detect_imu_taps(t, a, jerk_g=jg)
            r_ = sync_sensor(pack, taps, vstart, tol)
            if not r_.get("ok"):   # BLE jitter can exceed the tight tolerance: retry wider, flagged
                r2 = sync_sensor(pack, taps, vstart, 2 * tol)
                if r2.get("ok"):
                    r_ = r2; r_["widened_tolerance"] = True
            runs["%.1fg" % jg] = r_
        # primary: most consistent pairs, ties -> higher threshold (listed first)
        key = max(runs, key=lambda k: (runs[k].get("n_matched", 0), -runs[k].get("mad_ms", 1e9) if runs[k].get("ok") else 0))
        s = dict(runs[key]); s["jerk_threshold"] = key
        s["other_thresholds"] = {k: {kk: v.get(kk) for kk in ("ok", "n_taps", "n_matched", "offset_ms", "mad_ms", "confidence")}
                                 for k, v in runs.items() if k != key}
        res["sensors"][name] = s
    s1, s2 = res["sensors"].get("imu.csv"), res["sensors"].get("imu_s2.csv")
    if s1 and s2 and s1.get("ok") and s2.get("ok"):
        res["s2_minus_s1_ms"] = s2["offset_ms"] - s1["offset_ms"]
    return res


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("session_dir")
    ap.add_argument("--wav")
    ap.add_argument("--out")
    ap.add_argument("--tol-ms", type=float, default=25.0)
    ap.add_argument("--jerk", type=float, nargs="+", default=[4.0, 2.5])
    a = ap.parse_args()
    r = analyse(a.session_dir, a.wav, a.tol_ms, tuple(a.jerk))
    out = a.out or os.path.join(a.session_dir, "audio_sync.json")
    json.dump(r, open(out, "w"), indent=2)
    print("audio %.1f s, global loud onsets (info only): %d" % (r["audio_duration_s"], r["n_global_onsets_info"]))
    for k, s in r["sensors"].items():
        if not s.get("ok"):
            print("%s: NO SYNC (%s; %s consistent of %d taps)" % (k, s.get("reason"), s.get("n_matched"), s.get("n_taps")))
            continue
        print("%s [jerk>=%s]: lag(offset) %.1f ms, MAD %.1f ms, spread %.0f..%.0f, n=%d/%d taps, confidence %s"
              % (k, s["jerk_threshold"], s["offset_ms"], s["mad_ms"], s["spread_ms"][0], s["spread_ms"][1], s["n_matched"], s["n_taps"], s["confidence"]))
        print("   " + s["precision_note"])
        for p in s["pairs"]:
            print("   tap %.3f s  audio %.4f s  lag %.1f ms  impulse x%.0f" % (p["tap_s"], p["audio_s"], p["lag_ms"], p["impulse_ratio"]))
        if "drift_ms" in s:
            print("   start %.1f ms (n=%d), end %.1f ms (n=%d), drift %.1f ms" % (s["start_offset_ms"], s["n_start"], s["end_offset_ms"], s["n_end"], s["drift_ms"]))
        if "end_single_candidate" in s:
            print("   end single candidate (not used):", s["end_single_candidate"])
        print("   other thresholds:", s["other_thresholds"])
    if "s2_minus_s1_ms" in r:
        print("s2 - s1 offset difference: %.1f ms" % r["s2_minus_s1_ms"])
    print("wrote", out)


if __name__ == "__main__":
    main()
