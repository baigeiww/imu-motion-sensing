"""Estimate per-session, per-sensor IMU->video time offset from human-checked contact times.
Feature: acceleration jerk peak (|d acc|/dt, g/s) near each contact. offset = t_imu_peak - t_contact, with t_imu_peak the
UNCORRECTED video time (retimedNs - videoStartNanos). A positive median means the IMU clock runs late vs video,
i.e. subtract it to align. Strokes are used only if the jerk peak is clearly above the local noise."""
import csv, json, sys
import numpy as np
ROOT = sys.argv[1] if len(sys.argv) > 1 else "."
SESS = ["20261219_183238", "20261219_184821", "20261219_185121"]
WIN = (-0.35, 0.35)       # search window around the human contact (s)
MIN_RATIO = 4.0           # peak jerk vs median jerk in +-2 s
rows = [r for r in csv.DictReader(open(f"{ROOT}/docs/labeling/labels_all.csv", encoding="utf-8-sig")) if r["label"] != "none" and r["manual"] != "1"]
out = []
for s in SESS:
    t0 = int(json.load(open(f"{ROOT}/测量数据/{s}/meta.json"))["videoStartNanos"])
    for slot in "12":
        d = list(csv.DictReader(open(f"{ROOT}/测量数据/{s}/imu_retimed_raw_{slot}.csv")))
        t = (np.array([int(r["retimedNs"]) for r in d]) - t0) / 1e9
        a = np.array([[float(r["axG"]), float(r["ayG"]), float(r["azG"])] for r in d])
        j = np.linalg.norm(np.diff(a, axis=0), axis=1) / np.maximum(np.diff(t), 0.004); tj = t[1:]
        offs = []
        for r in rows:
            if r["session"] != s or r["sensor"] != slot: continue
            c = float(r["contact_t_s"]); m = (tj >= c + WIN[0]) & (tj <= c + WIN[1])
            wide = (tj >= c - 2) & (tj <= c + 2)
            if m.sum() < 10: continue
            k = np.argmax(j[m]); ratio = j[m][k] / (np.median(j[wide]) + 1e-6)
            offs.append((c, tj[m][k] - c, ratio, ratio >= MIN_RATIO, r["label"], r["id"]))
        out.append((s, slot, offs))
def st(x):
    x = np.array(x); return f"n={len(x)} 中位{np.median(x):+.3f} MAD{np.median(abs(x-np.median(x))):.3f} P10/P90 {np.percentile(x,10):+.3f}/{np.percentile(x,90):+.3f}"
res = {}
for s, slot, offs in out:
    ok = [o for o in offs if o[3]]
    print(f"{s} s{slot}: 参考击球 {len(offs)}，撞击明显 {len(ok)}")
    if len(ok) >= 5:
        print("   全部", st([o[1] for o in ok]))
        cs = np.median([o[0] for o in ok]); e = [o[1] for o in ok if o[0] <= cs]; l = [o[1] for o in ok if o[0] > cs]
        print("   前半", st(e), "| 后半", st(l))
        for lab in ("loop", "push", "other"):
            x = [o[1] for o in ok if o[4] == lab]
            if len(x) >= 5: print("   ", lab, st(x))
        res[f"{s}_s{slot}"] = dict(n=len(ok), median_s=float(np.median([o[1] for o in ok])), mad_s=float(np.median(abs(np.array([o[1] for o in ok]) - np.median([o[1] for o in ok])))))
json.dump(res, open(f"{ROOT}/docs/measurements/impact_alignment.json", "w"), indent=1, ensure_ascii=False)
