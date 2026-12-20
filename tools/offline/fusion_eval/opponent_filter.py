"""Drop a player's vision detection if the opponent has a detection with a higher normalised score within +-W seconds.
Uses detections only (no labels). W chosen leave-one-session-out by F1 on the other two sessions.
Usage: opponent_filter.py <imu_adj_dir>"""
import csv, sys, glob, collections
import numpy as np
D = sys.argv[1]; TOL = 0.30
SESS = ["20261219_183238", "20261219_184821", "20261219_185121"]
ref = [r for r in csv.DictReader(open("docs/labeling/labels_all.csv", encoding="utf-8-sig")) if r["manual"] != "1" and r["label"] != "none"]
def load(pat):
    o = collections.defaultdict(list)
    for p in sorted(glob.glob(pat)):
        for r in csv.DictReader(open(p)): o[r["session"], r["player"]].append((float(r["t_video_s"]), float(r["score"])))
    return o
imu, vis = load(f"{D}/imu_adj_*.csv"), load("docs/labeling/vision_detections_2*.csv")
def match(c, dets):
    pairs = sorted((abs(d[0] - x), i, j) for i, x in enumerate(c) for j, d in enumerate(dets) if abs(d[0] - x) <= TOL)
    ui, uj, n = set(), set(), 0
    for _, i, j in pairs:
        if i in ui or j in uj: continue
        ui.add(i); uj.add(j); n += 1
    return n
def filt(s, W, norm=True):
    out = {}
    med = {pl: np.median([d[1] for d in vis[s, pl]]) for pl in ("left", "right")} if norm else {"left": 1, "right": 1}
    for pl, op in (("left", "right"), ("right", "left")):
        keep = []
        for t, sc in vis[s, pl]:
            n = sc / med[pl]
            if W > 0 and any(abs(t - u) <= W and v / med[op] > n for u, v in vis[s, op]): continue
            keep.append((t, sc))
        out[pl] = keep
    return out
def score(sessions, W, mode):
    tp = nd = nref = 0
    for s in sessions:
        f = filt(s, W)
        for pl in ("left", "right"):
            c = [float(r["contact_t_s"]) for r in ref if r["session"] == s and r["player"] == pl]
            I = imu[s, pl]; V = f[pl]
            if mode == "vis": dets = V
            else: dets = I + [d for d in V if not any(abs(d[0] - t) <= 0.2 for t, _ in I) and d[1] >= THR]
            tp += match(c, dets); nd += len(dets); nref += len(c)
    return tp / nref, tp / max(nd, 1), 2 * tp / (nref + nd)
THR = np.percentile([d[1] for v in vis.values() for d in v], 75)
Ws = (0, 0.15, 0.25, 0.35, 0.5, 0.75)
print("视觉单独：W(s) 召回 精确 F1（全部三场）")
for W in Ws: print(f"  W={W}: " + " ".join(f"{x:.1%}" for x in score(SESS, W, "vis")))
print("IMU + 高分视觉(前25%)：")
for W in Ws: print(f"  W={W}: " + " ".join(f"{x:.1%}" for x in score(SESS, W, "fuse")))
print("留一场：在另两场选 W（视觉 F1 最大），在留出场评估")
for mode in ("vis", "fuse"):
    tot = np.zeros(3); n = 0
    for held in SESS:
        rest = [s for s in SESS if s != held]; best = max(Ws, key=lambda W: score(rest, W, mode)[2])
        r = score([held], best, mode); b = score([held], 0, mode)
        print(f"  {mode} 留出{held} 选W={best}: 过滤后 {r[0]:.1%}/{r[1]:.1%}/{r[2]:.1%}  无过滤 {b[0]:.1%}/{b[1]:.1%}/{b[2]:.1%}")
