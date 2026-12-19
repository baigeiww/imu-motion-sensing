#!/usr/bin/env python3
"""Find racket-tap impact frames in video.mp4 and align them to the IMU tap sequence.

Usage: video_taps.py session_dir [--out video_taps.csv] [--max-offset 3.0] [--tol-ms 50] [--no-jpeg]

Method
 1. Decode video; time of frame i = CAP_PROP_POS_MSEC (frame index kept).
 2. Motion energy d[i] = mean of the 5 most active 16x16 cells of the global-shift-compensated absolute gray
    difference between frame i-1 and i (focuses on the region with most motion).
 3. Impact candidate at frame i = fast approach then abrupt stop: d[i] is high and d[i+1] is much lower.
    Score = (d[i]-d[i+1]) / robust-scale. i is the last moving frame (rackets touch).
 4. IMU taps (events.csv type=tap, tNanos = phone clock) are merged when s1/s2 see the same hit; if >=3 such
    two-sensor taps exist only those are used (deliberate racket-on-racket taps).
    phone_time(video frame) = videoStartNanos + t_video + offset. Search offset in +-max-offset s and
    pick the one maximising matched taps (tolerance --tol-ms), tie-break on residual RMS. The irregular
    spacing of the taps makes a wrong offset unlikely to match 3+ taps in a row; we report how many
    distinct alternative offsets match nearly as well.
Resolution: one frame = 1/fps (33 ms at 30 fps), so residual below about +-17 ms is not meaningful.
The result is a CANDIDATE offset; it is not proven.
"""
import argparse, csv, json, os, sys
import numpy as np
import cv2


def motion_signal(video_path, scale_w=256, grid=16, topk=5):
    """Per-frame motion energy: global-shift compensated abs difference, mean of the topk most active grid cells.
    Returns (times_s, energy, locations(x_norm,y_norm of the most active cell))."""
    cap = cv2.VideoCapture(video_path)
    if not cap.isOpened():
        raise OSError("cannot open video: %s" % video_path)
    times, d, locs = [], [], []
    prev, win = None, None
    while True:
        ok, fr = cap.read()
        if not ok:
            break
        t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000.0
        h, w = fr.shape[:2]
        sh = max(grid, int(round(h * scale_w / w / grid)) * grid)
        sw = (scale_w // grid) * grid
        g = cv2.cvtColor(fr, cv2.COLOR_BGR2GRAY)
        g = cv2.resize(g, (sw, sh), interpolation=cv2.INTER_AREA)
        g = cv2.GaussianBlur(g, (3, 3), 0).astype(np.float32)
        if win is None:
            win = cv2.createHanningWindow((sw, sh), cv2.CV_32F)
        if prev is None:
            e, loc = 0.0, (0.5, 0.5)
        else:
            try:
                (dx, dy), _ = cv2.phaseCorrelate(prev, g, win)
            except cv2.error:
                dx = dy = 0.0
            if abs(dx) > 8 or abs(dy) > 8:
                dx = dy = 0.0
            p = cv2.warpAffine(prev, np.float32([[1, 0, dx], [0, 1, dy]]), (sw, sh), borderMode=cv2.BORDER_REPLICATE)
            diff = np.abs(g - p)
            cells = diff.reshape(sh // grid, grid, sw // grid, grid).mean(axis=(1, 3))
            flat = cells.ravel()
            e = float(np.sort(flat)[-topk:].mean())
            k = int(np.argmax(flat))
            loc = ((k % cells.shape[1] + 0.5) / cells.shape[1], (k // cells.shape[1] + 0.5) / cells.shape[0])
        prev = g
        times.append(t)
        d.append(e)
        locs.append(loc)
    cap.release()
    times = np.array(times)
    if len(times) > 2 and times[-1] <= 0:  # POS_MSEC unusable: fall back to index/fps
        fps = cv2.VideoCapture(video_path).get(cv2.CAP_PROP_FPS) or 30.0
        times = np.arange(len(times)) / fps
    return times, np.array(d), locs


def find_impacts(d, min_sep=5, drop_frac=0.35, z=1.0):
    """Frames i = last fast-moving frame: d[i] is a local maximum (+-2 frames), well above the typical level, and
    within 2 frames the energy falls by at least drop_frac of d[i]. Score = drop / robust scale."""
    n = len(d)
    if n < 6:
        return []
    med = np.median(d)
    scale = 1.4826 * np.median(np.abs(d - med)) + 1e-6
    cands = []
    for i in range(2, n - 2):
        if d[i] < d[i - 2:i + 3].max():
            continue
        drop = d[i] - min(d[i + 1], d[i + 2])
        if drop >= drop_frac * d[i] and (d[i] - med) / scale >= z:
            cands.append((i, float(drop / scale)))
    cands.sort(key=lambda c: -c[1])
    kept = []
    for i, s in cands:
        if all(abs(i - j) >= min_sep for j, _ in kept):
            kept.append((i, s))
    kept.sort()
    return kept


def load_imu_taps(events_path, merge_s=0.15):
    """Merged IMU taps in phone-clock seconds: list of (t, n_sensors)."""
    rows = []
    with open(events_path) as f:
        for r in csv.DictReader(f):
            if r["type"] == "tap":
                rows.append((int(r["tNanos"]) / 1e9, r["detail"].split()[0]))
    rows.sort()
    groups = []
    for t, s in rows:
        if groups and t - groups[-1][-1][0] < merge_s:
            groups[-1].append((t, s))
        else:
            groups.append([(t, s)])
    return [(float(np.median([t for t, _ in g])), len({s for _, s in g})) for g in groups]


def match(video_t, imu_t, max_offset, tol, step=0.002):
    """phone_t = video_t + off (video_t already includes videoStart). Returns best, list of (off, n, rms)."""
    video_t = np.asarray(video_t)
    imu_t = np.asarray(imu_t)
    res = []
    if len(video_t) == 0 or len(imu_t) == 0:
        return None, res
    # candidate offsets come from every (imu, video) pair, refined on a grid for scoring
    offs = np.unique(np.round((imu_t[:, None] - video_t[None, :]).ravel() / step) * step)
    offs = offs[np.abs(offs) <= max_offset]
    for off in offs:
        pred = video_t + off
        used, resid = set(), []
        for t in imu_t:
            j = int(np.argmin(np.abs(pred - t)))
            if abs(pred[j] - t) <= tol and j not in used:
                used.add(j)
                resid.append(pred[j] - t)
        if resid:
            r = np.array(resid)
            res.append((float(off), len(r), float(np.sqrt(np.mean(r ** 2)))))
    if not res:
        return None, res
    res.sort(key=lambda x: (-x[1], x[2]))
    return res[0], res


def refine(video_t, imu_t, off, tol):
    pred = video_t + off
    pairs = []
    used = set()
    for k, t in enumerate(imu_t):
        j = int(np.argmin(np.abs(pred - t)))
        if abs(pred[j] - t) <= tol and j not in used:
            used.add(j)
            pairs.append((k, j))
    if not pairs:
        return off, pairs
    off2 = float(np.mean([imu_t[k] - video_t[j] for k, j in pairs]))
    return off2, pairs


def save_jpegs(video_path, frames, scores, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    cap = cv2.VideoCapture(video_path)
    want = {}
    for f in frames:
        for k in range(-2, 3):
            want[f + k] = f
    saved = []
    idx = 0
    while want:
        ok, fr = cap.read()
        if not ok:
            break
        if idx in want:
            c = want.pop(idx)
            cv2.putText(fr, "tap candidate frame %d (this %d, %+d)" % (c, idx, idx - c), (10, 30),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.9, (0, 255, 255) if idx == c else (255, 255, 255), 2)
            p = os.path.join(out_dir, "tap_f%05d_%+d.jpg" % (c, idx - c))
            cv2.imwrite(p, fr)
            saved.append(p)
        idx += 1
    cap.release()
    return saved


def analyse(session_dir, max_offset=3.0, tol_s=0.05, jpeg_dir=None, video_name="video.mp4"):
    meta = json.load(open(os.path.join(session_dir, "meta.json")))
    vstart = int(meta["videoStartNanos"]) / 1e9
    vpath = os.path.join(session_dir, video_name)
    times, d, locs = motion_signal(vpath)
    imp = find_impacts(d)
    fps = (len(times) - 1) / (times[-1] - times[0]) if len(times) > 1 else 30.0
    imu = load_imu_taps(os.path.join(session_dir, "events.csv"))
    # taps seen by both sensors are the deliberate racket-on-racket hits; rally hits are single-sensor noise here
    sync = [(t, n) for t, n in imu if n >= 2]
    if len(sync) >= 3:
        imu = sync
    imu_t = np.array([t for t, _ in imu])
    vt = np.array([vstart + times[i] for i, _ in imp])
    best, allres = match(vt, imu_t, max_offset, tol_s)
    out = {"fps": fps, "frames": len(times), "impacts": imp, "imu": imu, "times": times, "vstart": vstart,
           "locs": locs, "best": None}
    if best:
        off, pairs = refine(vt, imu_t, best[0], tol_s)
        resid = [(vt[j] + off - imu_t[k]) for k, j in pairs]
        # alternatives: distinct offsets (>100 ms from best) with matched count >= best-1
        alts = sorted({round(o, 1) for o, n, r in allres if n >= best[1] - 1 and abs(o - off) > 0.1})
        out["best"] = {"offset_s": off, "n_match": len(pairs), "pairs": pairs, "resid_s": resid,
                       "rms_s": float(np.sqrt(np.mean(np.square(resid)))), "alts": alts}
    if jpeg_dir and imp:
        out["jpegs"] = save_jpegs(vpath, [i for i, _ in imp], None, jpeg_dir)
    return out


def confidence(o, tol_s):
    b = o["best"]
    if not b:
        return "NO MATCH: no candidate offset aligns any IMU tap."
    n, nimu, nimp = b["n_match"], len(o["imu"]), len(o["impacts"])
    frame = 1.0 / o["fps"]
    if n < 2:
        return ("Confidence NONE: only %d IMU tap matched among %d video candidates; one match fits any offset, so no offset "
                "is established (resolution 1 frame = %.0f ms)." % (n, nimp, frame * 1e3))
    if n >= 4 and not b["alts"] and b["rms_s"] <= frame:
        lvl = "HIGH (still a candidate)"
    elif n >= 3 and len(b["alts"]) <= 1:
        lvl = "MEDIUM"
    else:
        lvl = "LOW"
    return ("Confidence %s: %d of %d IMU taps matched %d video candidates, residual RMS %.0f ms, %d alternative offset(s) "
            "(>100 ms away) match nearly as well. Resolution 1 frame = %.0f ms; residual below ~%.0f ms is not meaningful."
            % (lvl, n, nimu, nimp, b["rms_s"] * 1e3, len(b["alts"]), frame * 1e3, frame * 500))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("session_dir")
    ap.add_argument("--out", default="video_taps.csv")
    ap.add_argument("--max-offset", type=float, default=3.0, help="search +-s around videoStartNanos")
    ap.add_argument("--tol-ms", type=float, default=50.0)
    ap.add_argument("--no-jpeg", action="store_true")
    a = ap.parse_args()
    jd = None if a.no_jpeg else os.path.join(os.path.dirname(os.path.abspath(__file__)), "tmp_video_taps")
    try:
        o = analyse(a.session_dir, a.max_offset, a.tol_ms / 1e3, jd)
    except (OSError, KeyError, ValueError) as e:
        sys.exit("failed: %s" % e)
    b = o["best"]
    matched = {j: k for k, j in b["pairs"]} if b else {}
    out_path = a.out if os.path.isabs(a.out) else os.path.join(a.session_dir, a.out)
    with open(out_path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["frame", "video_t_s", "score", "x_norm", "y_norm", "phone_t_ns_est", "matched_imu_t_ns", "resid_ms"])
        for n_, (i, s) in enumerate(o["impacts"]):
            off = b["offset_s"] if b else 0.0
            pt = o["vstart"] + o["times"][i] + off
            k = matched.get(n_)
            mt = int(o["imu"][k][0] * 1e9) if k is not None else ""
            res = "%.1f" % ((pt - o["imu"][k][0]) * 1e3) if k is not None else ""
            w.writerow([i, "%.3f" % o["times"][i], "%.1f" % s, "%.2f" % o["locs"][i][0], "%.2f" % o["locs"][i][1],
                        int(pt * 1e9), mt, res])
    print("frames %d, fps %.2f, impact candidates %d, merged IMU taps %d" % (o["frames"], o["fps"], len(o["impacts"]), len(o["imu"])))
    if b:
        print("video->phone offset (beyond videoStartNanos): %+.0f ms" % (b["offset_s"] * 1e3))
        for (k, j), r in zip(b["pairs"], b["resid_s"]):
            print("  IMU tap +%.2fs  <-> frame %d (video %.3fs)  residual %+.0f ms" %
                  (o["imu"][k][0] - o["vstart"], o["impacts"][j][0], o["times"][o["impacts"][j][0]], r * 1e3))
    print(confidence(o, a.tol_ms / 1e3))
    print("wrote", out_path)
    if o.get("jpegs"):
        print("saved %d jpegs in %s" % (len(o["jpegs"]), jd))


if __name__ == "__main__":
    main()
